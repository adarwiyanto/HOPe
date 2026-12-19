<?php

/** Use transaction totals reconstructed from item lines, not repeated grand_total. */
function pos_daily_report_summarize(array $rows): array {
  $transactions = [];
  foreach ($rows as $row) {
    $code = $row['transaction_code'];
    if (!isset($transactions[$code])) {
      $transactions[$code] = [
        'method' => strtolower((string)$row['payment_method']),
        'subtotal' => 0.0, 'discount' => 0.0, 'tax' => 0.0, 'fee' => 0.0,
        'returned' => false, 'items' => [],
      ];
    }
    $tx =& $transactions[$code];
    $tx['subtotal'] += (float)$row['total'];
    $tx['discount'] = max($tx['discount'], (float)$row['discount_amount']);
    $tx['tax'] = max($tx['tax'], (float)$row['tax_amount']);
    $tx['fee'] = max($tx['fee'], (float)$row['extra_fee']);
    $tx['returned'] = $tx['returned'] || !empty($row['returned_at']);
    $tx['items'][] = $row;
    unset($tx);
  }
  $summary = [
    'transactions' => count($transactions), 'active' => 0, 'returns' => 0,
    'qty' => 0.0, 'gross' => 0.0, 'refunds' => 0.0, 'net' => 0.0,
    'payments' => ['cash' => 0.0, 'qris' => 0.0, 'other' => 0.0],
    'products' => [],
  ];
  foreach ($transactions as $tx) {
    $amount = max(0, $tx['subtotal'] - $tx['discount'] + $tx['tax'] + $tx['fee']);
    $summary['gross'] += $amount;
    if ($tx['returned']) {
      $summary['returns']++;
      $summary['refunds'] += $amount;
      continue;
    }
    $summary['active']++;
    $summary['net'] += $amount;
    $method = in_array($tx['method'], ['cash', 'qris'], true) ? $tx['method'] : 'other';
    $summary['payments'][$method] += $amount;
    foreach ($tx['items'] as $row) {
      $id = (int)$row['product_id'];
      if (!isset($summary['products'][$id])) {
        $summary['products'][$id] = ['name' => $row['product_name'], 'qty' => 0.0, 'subtotal' => 0.0];
      }
      $summary['qty'] += (float)$row['qty'];
      $summary['products'][$id]['qty'] += (float)$row['qty'];
      $summary['products'][$id]['subtotal'] += (float)$row['total'];
    }
  }
  $summary['products'] = array_values($summary['products']);
  usort($summary['products'], fn($a, $b) => strcasecmp($a['name'], $b['name']));
  return $summary;
}

/** Read the active branch's POS rows for one WIB business date, without schema/data mutations. */
function pos_daily_report_fetch(PDO $db, int $branchId, DateTimeImmutable $day): array {
  // Legacy installations may not yet have sales revision columns.
  $columns = array_column($db->query('SHOW COLUMNS FROM sales')->fetchAll(PDO::FETCH_ASSOC), 'Field');
  $optional = [];
  foreach (['discount_amount', 'tax_amount', 'extra_fee'] as $column) {
    $optional[] = in_array($column, $columns, true) ? "s.$column" : "0 AS $column";
  }
  $revisionWhere = in_array('is_active_revision', $columns, true) ? 'AND s.is_active_revision=1' : '';
  $optionalSql = implode(', ', $optional);
  // sold_at is a TIMESTAMP; use a WIB session for the half-open day interval.
  $db->exec("SET time_zone='+07:00'");
  $stmt = $db->prepare("SELECT s.transaction_code, s.product_id, p.name AS product_name,
      s.qty, s.total, s.payment_method, s.returned_at, $optionalSql
    FROM sales s JOIN products p ON p.id=s.product_id
    WHERE s.branch_id=? AND s.transaction_code LIKE 'TRX-%'
      AND s.sold_at>=? AND s.sold_at<? $revisionWhere
    ORDER BY s.transaction_code, s.id");
  $stmt->execute([$branchId, $day->format('Y-m-d H:i:s'), $day->modify('+1 day')->format('Y-m-d H:i:s')]);
  return pos_daily_report_summarize($stmt->fetchAll(PDO::FETCH_ASSOC));
}
