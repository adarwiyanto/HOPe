-- HOPe repository: apply after backup and inventory migrations.
CREATE TABLE IF NOT EXISTS dapur_incoming_shipments (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, shipment_no VARCHAR(60) NOT NULL UNIQUE,
 product_id INT NOT NULL, branch_id INT NOT NULL, qty DECIMAL(18,4) NOT NULL,
 unit VARCHAR(40) NOT NULL, unit_cost DECIMAL(18,6) NOT NULL, transfer_price DECIMAL(18,2) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS dapur_incoming_receipts (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, shipment_id BIGINT NOT NULL,
 receipt_key CHAR(32) NOT NULL UNIQUE, qty DECIMAL(18,4) NOT NULL,
 received_at DATETIME NOT NULL, received_by VARCHAR(180) NOT NULL, received_by_id INT NOT NULL,
 FOREIGN KEY(shipment_id) REFERENCES dapur_incoming_shipments(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
