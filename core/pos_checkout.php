<?php
require_once __DIR__ . '/inventory.php';

final class PosCheckoutConflict extends RuntimeException {
  public function __construct(public readonly string $reason, string $message) {
    parent::__construct($message);
  }
}

function pos_minor(string $amount): int {
  if (!preg_match('/^([0-9]{1,13})(?:\.([0-9]{1,2}))?$/D', $amount, $parts)) {
    throw new InvalidArgumentException('Nominal penjualan tidak valid.');
  }
  return (int)$parts[1] * 100 + (int)str_pad($parts[2] ?? '', 2, '0');
}

function pos_decimal(int $minor): string {
  return intdiv($minor, 100) . '.' . str_pad((string)($minor % 100), 2, '0', STR_PAD_LEFT);
}

/** The caller owns the transaction and must use READ COMMITTED for stock reads. */
function pos_post_checkout(
  PDO $db,
  int $branchId,
  int $userId,
  bool $isOwner,
  array $productsById,
  array $cart,
  array $rewardCart,
  array $bypassItems,
  int $orderId,
  string $paymentMethod,
  ?string $paymentProofPath,
  ?string $transactionCode = null,
  ?int $occurredAt = null,
  string $expectedOrderStatus = 'processing',
  array $expectedRewards = []
): array {
  if (!$db->inTransaction()) throw new LogicException('POS checkout requires an open transaction.');
  $transactionCode ??= 'TRX-' . date('YmdHis') . '-' . strtoupper(bin2hex(random_bytes(2)));
  $customer = null;
  if ($orderId > 0) {
    $orderQuery = $db->prepare("SELECT * FROM orders WHERE id=? FOR UPDATE");
    $orderQuery->execute([$orderId]);
    $order = $orderQuery->fetch();
    if (!$order || $order['status'] !== $expectedOrderStatus) {
      throw new PosCheckoutConflict('ORDER_CONFLICT', 'Status pesanan telah berubah.');
    }
    $customerQuery = $db->prepare("SELECT * FROM customers WHERE id=? FOR UPDATE");
    $customerQuery->execute([$order['customer_id']]);
    $customer = $customerQuery->fetch();
    if (!$customer) throw new PosCheckoutConflict('ORDER_CONFLICT', 'Pelanggan tidak ditemukan.');
  } elseif ($rewardCart) {
    throw new PosCheckoutConflict('LOYALTY_CONFLICT', 'Reward memerlukan pesanan aktif.');
  }

  ksort($cart, SORT_NUMERIC);
  $lockProduct = $db->prepare("SELECT * FROM products WHERE id=? FOR UPDATE");
  foreach ($cart as $pid => $qty) {
    $lockProduct->execute([$pid]);
    $product = $lockProduct->fetch();
    if (!$product || (int)$product['show_on_pos'] !== 1) {
      throw new PosCheckoutConflict('PRODUCT_POLICY_CONFLICT', 'Produk sudah tidak tersedia.');
    }
    if ((string)$product['price'] !== (string)($productsById[$pid]['price'] ?? '')) {
      throw new PosCheckoutConflict('PRICE_CONFLICT', 'Harga produk telah berubah.');
    }
    $productsById[$pid] = $product;
  }

  $saleInsert = $db->prepare("INSERT INTO sales
    (transaction_code, product_id, qty, price_each, total, payment_method, payment_proof_path, created_by, branch_id, sold_at)
    VALUES (?,?,?,?,?,?,?,?,?,COALESCE(FROM_UNIXTIME(?), CURRENT_TIMESTAMP))");
  $receiptItems = [];
  $totalMinor = 0;
  foreach ($cart as $pid => $qty) {
    $product = $productsById[$pid];
    $qty = (int)$qty;
    if ($qty <= 0) throw new PosCheckoutConflict('INVALID_SALE_LINE', 'Jumlah produk tidak valid.');
    $bypass = $isOwner && !empty($bypassItems[$pid]);
    $tracked = $product['product_type'] !== 'service' && (int)$product['track_stock'] === 1;
    $baseQty = round($qty * (float)($product['sale_to_base_factor'] ?? 1), 4);
    $productionId = null;
    if ($tracked && !$bypass) {
      $shortage = round($baseQty - branch_stock($branchId, (int)$pid), 4);
      if ($shortage > 0 && $product['product_type'] === 'finished_good') {
        if (setting('pos_autoproduction_enabled', '1') !== '1') {
          throw new PosCheckoutConflict('STOCK_CONFLICT', 'Stok barang jadi tidak cukup dan auto-production POS nonaktif.');
        }
        $bom = get_active_bom_for_product((int)$pid, $branchId);
        if (!$bom) {
          throw new PosCheckoutConflict('BOM_CONFLICT', 'Stok barang jadi kurang dan BOM aktif tidak tersedia.');
        }
        try {
          $requirements = explode_bom_requirements((int)$bom['id'], $shortage);
        } catch (PDOException $e) {
          throw $e;
        } catch (Exception $e) {
          throw new PosCheckoutConflict('BOM_CONFLICT', $e->getMessage());
        }
        if (!$requirements) throw new PosCheckoutConflict('BOM_CONFLICT', 'BOM aktif tidak memiliki bahan.');
        $required = [];
        foreach ($requirements as $item) {
          $materialId = (int)$item['material_product_id'];
          $required[$materialId] = ($required[$materialId] ?? 0) + (float)$item['required_qty'];
        }
        ksort($required, SORT_NUMERIC);
        foreach ($required as $materialId => $amount) {
          $lockProduct->execute([$materialId]);
          if (branch_stock($branchId, $materialId) < round($amount, 4)) {
            throw new PosCheckoutConflict('STOCK_CONFLICT', 'Stok bahan baku tidak mencukupi untuk auto-production.');
          }
        }
        $productionId = create_production_with_items($db, [
          'production_no' => 'APR-' . date('YmdHis') . '-' . strtoupper(bin2hex(random_bytes(4))),
          'branch_id' => $branchId, 'bom_id' => (int)$bom['id'], 'finished_product_id' => (int)$pid,
          'production_date' => (new DateTimeImmutable('@' . ($occurredAt ?? time())))
            ->setTimezone(new DateTimeZone('Asia/Jakarta'))->format('Y-m-d'),
          'qty_to_produce' => $shortage, 'status' => 'draft', 'mode_source' => 'pos_auto',
          'notes' => 'Auto production from POS checkout', 'created_by' => $userId,
        ], $requirements);
        post_production($productionId, $userId, 'pos_sale_autoproduction_consume', 'pos_sale_autoproduction_output');
      }
      if (branch_stock($branchId, (int)$pid) < $baseQty && setting('pos_autoproduction_allow_negative', '0') !== '1') {
        throw new PosCheckoutConflict('STOCK_CONFLICT', 'Stok tidak cukup untuk menyelesaikan penjualan POS.');
      }
    }

    $price = pos_minor((string)$product['price']);
    $lineTotal = $price * $qty;
    if (!is_int($lineTotal) || $lineTotal > 999999999999999 - $totalMinor) {
      throw new PosCheckoutConflict('TOTAL_MISMATCH', 'Total transaksi melebihi batas.');
    }
    $saleInsert->execute([$transactionCode, $pid, $qty, pos_decimal($price), pos_decimal($lineTotal),
      $paymentMethod, $paymentProofPath, $userId, $branchId, $occurredAt]);
    $saleId = (int)$db->lastInsertId();
    if ($tracked) {
      add_stock_ledger(['branch_id' => $branchId, 'product_id' => $pid, 'trans_type' => 'pos_sale',
        'ref_table' => 'sales', 'ref_id' => $saleId, 'qty_out' => $baseQty, 'created_by' => $userId,
        'note' => 'Penjualan POS']);
    }
    if ($productionId !== null) {
      $db->prepare("INSERT INTO sales_production_links (transaction_code, production_id, branch_id) VALUES (?,?,?)")
        ->execute([$transactionCode, $productionId, $branchId]);
    }
    $receiptItems[] = ['name' => $product['name'], 'qty' => $qty, 'price' => $price / 100,
      'subtotal' => $lineTotal / 100, 'is_reward' => false];
    $totalMinor += $lineTotal;
  }

  $redeemed = 0;
  $rewardQuery = $db->prepare("SELECT lr.points_required, p.* FROM loyalty_rewards lr JOIN products p ON p.id=lr.product_id
    WHERE lr.id=? AND p.pos_deactivated_at IS NULL FOR UPDATE");
  ksort($rewardCart, SORT_NUMERIC);
  foreach ($rewardCart as $rid => $qty) {
    $rewardQuery->execute([$rid]);
    $reward = $rewardQuery->fetch();
    if (!$reward || $qty <= 0 || ($expectedRewards && $expectedRewards[$rid] !==
        ['cost' => (int)$reward['points_required'], 'product_id' => (int)$reward['id']])) {
      throw new PosCheckoutConflict('LOYALTY_CONFLICT', 'Reward atau biaya poin telah berubah.');
    }
    $redeemed += (int)$reward['points_required'] * $qty;
    if ($redeemed > (int)$customer['loyalty_points']) {
      throw new PosCheckoutConflict('LOYALTY_CONFLICT', 'Saldo poin tidak mencukupi.');
    }
    $pid = (int)$reward['id'];
    $saleInsert->execute([$transactionCode, $pid, $qty, '0.00', '0.00',
      $paymentMethod, $paymentProofPath, $userId, $branchId, $occurredAt]);
    $saleId = (int)$db->lastInsertId();
    if ($reward['product_type'] !== 'service' && (int)$reward['track_stock'] === 1) {
      $baseQty = round($qty * (float)$reward['sale_to_base_factor'], 4);
      if (branch_stock($branchId, $pid) < $baseQty) {
        throw new PosCheckoutConflict('STOCK_CONFLICT', 'Stok reward tidak mencukupi.');
      }
      add_stock_ledger(['branch_id' => $branchId, 'product_id' => $pid, 'trans_type' => 'pos_sale',
        'ref_table' => 'sales', 'ref_id' => $saleId, 'qty_out' => $baseQty, 'created_by' => $userId,
        'note' => 'Penjualan POS reward']);
    }
    $receiptItems[] = ['name' => $reward['name'], 'qty' => $qty, 'price' => 0, 'subtotal' => 0, 'is_reward' => true];
  }

  if ($customer) {
    $earned = 0;
    $before = (int)$customer['loyalty_remainder'];
    $after = $before;
    $pointValue = (int)setting('loyalty_point_value', '0');
    if ($pointValue > 0) {
      $carry = setting('loyalty_remainder_mode', 'discard') === 'carry';
      $pointBase = intdiv($totalMinor + 50, 100) + ($carry ? $before : 0);
      $earned = intdiv($pointBase, $pointValue);
      $after = $carry ? $pointBase % $pointValue : 0;
    }
    $db->prepare("UPDATE customers SET loyalty_points=loyalty_points+?, loyalty_remainder=? WHERE id=?")
      ->execute([$earned - $redeemed, $after, $customer['id']]);
    $db->prepare("UPDATE orders SET status='completed', completed_at=COALESCE(FROM_UNIXTIME(?), CURRENT_TIMESTAMP) WHERE id=?")
      ->execute([$occurredAt, $orderId]);
    $db->prepare("UPDATE sales SET order_id=?, customer_id=?, customer_name=?, loyalty_points_earned=?,
      loyalty_points_redeemed=?, loyalty_remainder_before=?, loyalty_remainder_after=? WHERE transaction_code=?")
      ->execute([$orderId, $customer['id'], $customer['name'], $earned, $redeemed, $before, $after, $transactionCode]);
  }

  if (!$customer) {
    // A complete zero-effect snapshot distinguishes a guest sale from incomplete legacy history.
    $db->prepare("UPDATE sales SET loyalty_remainder_before=0, loyalty_remainder_after=0 WHERE transaction_code=?")
      ->execute([$transactionCode]);
  }

  $db->prepare("UPDATE sales SET base_sale_code=?, grand_total=? WHERE transaction_code=?")
    ->execute([$transactionCode, pos_decimal($totalMinor), $transactionCode]);

  return ['transaction_code' => $transactionCode, 'items' => $receiptItems, 'total' => $totalMinor / 100,
    'total_minor' => $totalMinor, 'sale_id' => $saleId ?? null];
}
