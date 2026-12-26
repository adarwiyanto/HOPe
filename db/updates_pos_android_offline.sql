CREATE TABLE IF NOT EXISTS pos_android_grants (
  token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  device_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id INT NOT NULL,
  branch_id INT NOT NULL,
  password_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  issued_at BIGINT NOT NULL,
  offline_until BIGINT NOT NULL,
  expires_at BIGINT NOT NULL,
  KEY idx_pos_android_device (device_id, user_id, branch_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS pos_android_operations (
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  device_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id INT NOT NULL,
  branch_id INT NOT NULL,
  payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  transaction_code VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
) ENGINE=InnoDB;

ALTER TABLE sales
  ADD COLUMN IF NOT EXISTS pos_product_name VARCHAR(180) NULL,
  ADD COLUMN IF NOT EXISTS pos_cashier_name VARCHAR(120) NULL,
  ADD COLUMN IF NOT EXISTS pos_tender DECIMAL(15,2) NULL,
  ADD COLUMN IF NOT EXISTS pos_occurred_at_ms BIGINT NULL,
  ADD INDEX IF NOT EXISTS idx_pos_branch_day (branch_id, sold_at);

ALTER TABLE products ADD COLUMN IF NOT EXISTS pos_deactivated_at TIMESTAMP NULL DEFAULT NULL;

CREATE TABLE IF NOT EXISTS pos_android_sync_clock (
  id TINYINT NOT NULL PRIMARY KEY,
  seq BIGINT NOT NULL
) ENGINE=InnoDB;
INSERT IGNORE INTO pos_android_sync_clock (id, seq) VALUES (1, 0);

-- The latest change per catalog ID or section doubles as a tombstone when the entity
-- no longer exists in the POS projection. The clock row serializes committed cursors.
CREATE TABLE IF NOT EXISTS pos_android_changes (
  topic VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  entity_id INT NOT NULL,
  seq BIGINT NOT NULL,
  PRIMARY KEY (topic, entity_id),
  KEY idx_pos_changes_seq (seq)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS pos_android_report_days (
  branch_id INT NOT NULL,
  business_day DATE NOT NULL,
  seq BIGINT NOT NULL,
  PRIMARY KEY (branch_id, business_day),
  KEY idx_pos_report_days_seq (branch_id, seq)
) ENGINE=InnoDB;

DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS hope_pos_mark_change(IN change_topic VARCHAR(16), IN change_id INT)
MODIFIES SQL DATA
BEGIN
  UPDATE pos_android_sync_clock SET seq=seq+1 WHERE id=1;
  INSERT INTO pos_android_changes (topic,entity_id,seq)
    SELECT change_topic, change_id, seq FROM pos_android_sync_clock WHERE id=1
    ON DUPLICATE KEY UPDATE seq=VALUES(seq);
END$$

CREATE PROCEDURE IF NOT EXISTS hope_pos_mark_report_day(IN sale_branch INT, IN sold_epoch BIGINT)
MODIFIES SQL DATA
BEGIN
  IF sale_branch IS NOT NULL AND sold_epoch IS NOT NULL THEN
    UPDATE pos_android_sync_clock SET seq=seq+1 WHERE id=1;
    INSERT INTO pos_android_report_days (branch_id,business_day,seq)
      SELECT sale_branch, DATE(TIMESTAMPADD(SECOND, sold_epoch, '1970-01-01 07:00:00')), seq
      FROM pos_android_sync_clock WHERE id=1
      ON DUPLICATE KEY UPDATE seq=VALUES(seq);
  END IF;
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_sales_insert AFTER INSERT ON sales
FOR EACH ROW
BEGIN
  IF NEW.transaction_code LIKE 'POS-%' OR NEW.transaction_code LIKE 'TRX-%' THEN
    CALL hope_pos_mark_report_day(NEW.branch_id, UNIX_TIMESTAMP(NEW.sold_at));
  END IF;
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_sales_update AFTER UPDATE ON sales
FOR EACH ROW
BEGIN
  IF NOT (OLD.branch_id <=> NEW.branch_id AND OLD.sold_at <=> NEW.sold_at
      AND OLD.transaction_code <=> NEW.transaction_code)
      AND (OLD.transaction_code LIKE 'POS-%' OR OLD.transaction_code LIKE 'TRX-%') THEN
    CALL hope_pos_mark_report_day(OLD.branch_id, UNIX_TIMESTAMP(OLD.sold_at));
  END IF;
  IF (NEW.transaction_code LIKE 'POS-%' OR NEW.transaction_code LIKE 'TRX-%')
      AND NOT (OLD.branch_id <=> NEW.branch_id AND OLD.sold_at <=> NEW.sold_at
        AND OLD.transaction_code <=> NEW.transaction_code AND OLD.is_active_revision <=> NEW.is_active_revision
        AND OLD.returned_at <=> NEW.returned_at AND OLD.total <=> NEW.total
        AND OLD.discount_amount <=> NEW.discount_amount AND OLD.tax_amount <=> NEW.tax_amount
        AND OLD.extra_fee <=> NEW.extra_fee AND OLD.product_id <=> NEW.product_id
        AND OLD.qty <=> NEW.qty AND OLD.payment_method <=> NEW.payment_method
        AND OLD.pos_product_name <=> NEW.pos_product_name) THEN
    CALL hope_pos_mark_report_day(NEW.branch_id, UNIX_TIMESTAMP(NEW.sold_at));
  END IF;
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_sales_delete AFTER DELETE ON sales
FOR EACH ROW
BEGIN
  IF OLD.transaction_code LIKE 'POS-%' OR OLD.transaction_code LIKE 'TRX-%' THEN
    CALL hope_pos_mark_report_day(OLD.branch_id, UNIX_TIMESTAMP(OLD.sold_at));
  END IF;
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_prevent_product_delete BEFORE DELETE ON products
FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Deactivate the product to preserve HOPe transaction history'$$

CREATE TRIGGER IF NOT EXISTS hope_pos_products_insert AFTER INSERT ON products
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('catalog', NEW.id);
  CALL hope_pos_mark_change('loyalty', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_products_update AFTER UPDATE ON products
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('bom', 0);
  IF OLD.id <> NEW.id THEN
    CALL hope_pos_mark_change('catalog', OLD.id);
  END IF;
  CALL hope_pos_mark_change('catalog', NEW.id);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_product_categories_insert AFTER INSERT ON product_categories
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('categories', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_product_categories_update AFTER UPDATE ON product_categories
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('categories', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_product_categories_delete AFTER DELETE ON product_categories
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('categories', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_stock_ledger_insert AFTER INSERT ON stock_ledger
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('stock', NEW.branch_id);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_stock_ledger_update AFTER UPDATE ON stock_ledger
FOR EACH ROW
BEGIN
  IF OLD.branch_id <> NEW.branch_id THEN
    CALL hope_pos_mark_change('stock', OLD.branch_id);
  END IF;
  CALL hope_pos_mark_change('stock', NEW.branch_id);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_stock_ledger_delete AFTER DELETE ON stock_ledger
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('stock', OLD.branch_id);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_bom_headers_insert AFTER INSERT ON bom_headers
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('bom', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_bom_headers_update AFTER UPDATE ON bom_headers
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('bom', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_bom_headers_delete AFTER DELETE ON bom_headers
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('bom', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_bom_items_insert AFTER INSERT ON bom_items
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('bom', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_bom_items_update AFTER UPDATE ON bom_items
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('bom', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_bom_items_delete AFTER DELETE ON bom_items
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('bom', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_loyalty_rewards_insert AFTER INSERT ON loyalty_rewards
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('loyalty', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_loyalty_rewards_update AFTER UPDATE ON loyalty_rewards
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('loyalty', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_loyalty_rewards_delete AFTER DELETE ON loyalty_rewards
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('loyalty', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_orders_insert AFTER INSERT ON orders
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('orders', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_orders_update AFTER UPDATE ON orders
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('orders', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_orders_delete AFTER DELETE ON orders
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('orders', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_order_items_insert AFTER INSERT ON order_items
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('orders', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_order_items_update AFTER UPDATE ON order_items
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('orders', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_order_items_delete AFTER DELETE ON order_items
FOR EACH ROW
BEGIN
  CALL hope_pos_mark_change('orders', 0);
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_customers_update AFTER UPDATE ON customers
FOR EACH ROW
BEGIN
  IF NOT (OLD.name <=> NEW.name AND OLD.loyalty_points <=> NEW.loyalty_points) THEN
    CALL hope_pos_mark_change('orders', 0);
  END IF;
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_settings_insert AFTER INSERT ON settings
FOR EACH ROW
BEGIN
  IF NEW.`key` IN ('pos_autoproduction_enabled', 'loyalty_point_value', 'loyalty_remainder_mode') THEN
    CALL hope_pos_mark_change('policy', 0);
  END IF;
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_settings_update AFTER UPDATE ON settings
FOR EACH ROW
BEGIN
  IF NEW.`key` IN ('pos_autoproduction_enabled', 'loyalty_point_value', 'loyalty_remainder_mode') AND NOT (OLD.value <=> NEW.value)  THEN
    CALL hope_pos_mark_change('policy', 0);
  END IF;
END$$

CREATE TRIGGER IF NOT EXISTS hope_pos_settings_delete AFTER DELETE ON settings
FOR EACH ROW
BEGIN
  IF OLD.`key` IN ('pos_autoproduction_enabled', 'loyalty_point_value', 'loyalty_remainder_mode') THEN
    CALL hope_pos_mark_change('policy', 0);
  END IF;
END$$
DELIMITER ;
