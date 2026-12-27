CREATE TABLE IF NOT EXISTS pos_stock_opname_reports (
  report_id CHAR(36) NOT NULL PRIMARY KEY,
  branch_id INT NOT NULL,
  user_id INT NOT NULL,
  counted_at DATETIME NOT NULL,
  submitted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  payload_hash CHAR(64) NOT NULL,
  items_json MEDIUMTEXT NOT NULL,
  note VARCHAR(500) NOT NULL DEFAULT '',
  KEY idx_pos_opname_branch_day (branch_id, counted_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
