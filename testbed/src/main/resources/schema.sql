CREATE TABLE IF NOT EXISTS entries (
    id INT PRIMARY KEY,
    entry_value VARCHAR(100) NOT NULL
);
INSERT IGNORE INTO entries (id, entry_value) VALUES (1, 'seed');

CREATE TABLE IF NOT EXISTS customer_orders (
    id BIGINT PRIMARY KEY,
    status VARCHAR(40) NOT NULL
);

CREATE TABLE IF NOT EXISTS order_items (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    sku VARCHAR(64) NOT NULL,
    CONSTRAINT fk_order_items_order FOREIGN KEY (order_id) REFERENCES customer_orders(id)
);

INSERT IGNORE INTO customer_orders (id, status) VALUES (1, 'CREATED'), (2, 'CREATED'), (3, 'CREATED');
INSERT IGNORE INTO order_items (id, order_id, sku) VALUES
    (1, 1, 'SKU-A1'),
    (2, 1, 'SKU-A2'),
    (3, 2, 'SKU-B1'),
    (4, 3, 'SKU-C1');
