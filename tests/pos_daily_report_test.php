<?php
require_once __DIR__ . '/../core/pos_daily_report.php';

function expect_same($expected, $actual, string $message): void {
  if ($expected !== $actual) throw new RuntimeException($message . ': ' . var_export($actual, true));
}

function item(string $tx, int $id, string $name, int $qty, int $total, string $method, array $extra = []): array {
  return $extra + [
    'transaction_code' => $tx, 'product_id' => $id, 'product_name' => $name,
    'qty' => $qty, 'total' => $total, 'payment_method' => $method,
    'returned_at' => null, 'discount_amount' => 0, 'tax_amount' => 0, 'extra_fee' => 0,
  ];
}

$rows = [
  item('TRX-A', 1, 'Mie', 2, 50000, 'cash', ['discount_amount' => 5000]),
  item('TRX-A', 2, 'Teh', 1, 5000, 'cash', ['discount_amount' => 5000]),
  item('TRX-B', 1, 'Mie', 1, 25000, 'qris'),
  item('TRX-B', 3, 'Reward', 1, 0, 'qris'),
  item('TRX-C', 1, 'Mie', 1, 25000, 'cash', ['returned_at' => '2026-12-19']),
  item('TRX-C', 2, 'Teh', 1, 5000, 'cash'),
  item('TRX-E', 2, 'Teh', 1, 5000, 'gofood'),
  item('TRX-D', 2, 'Teh', 2, 10000, 'transfer', ['tax_amount' => 1000, 'extra_fee' => 2000]),
];
$r = pos_daily_report_summarize($rows);
expect_same(5, $r['transactions'], 'Count transactions once');
expect_same(4, $r['active'], 'Active transactions');
expect_same(1, $r['returns'], 'Returned transaction');
expect_same(123000.0, $r['gross'], 'Gross');
expect_same(30000.0, $r['refunds'], 'Full returned transaction');
expect_same(93000.0, $r['net'], 'Net with discount once');
expect_same(['cash' => 50000.0, 'qris' => 25000.0, 'gofood' => 5000.0, 'other' => 13000.0], $r['payments'], 'Payments');
expect_same(8.0, $r['qty'], 'Item quantity excludes returns');
expect_same(['name' => 'Mie', 'qty' => 3.0, 'subtotal' => 75000.0], $r['products'][0], 'Product aggregation');
expect_same([], pos_daily_report_summarize([])['products'], 'Empty day');
expect_same(0.0, pos_daily_report_summarize([])['net'], 'Empty day net');
echo "POS daily report tests passed\n";
