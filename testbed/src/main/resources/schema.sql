CREATE TABLE IF NOT EXISTS entries (
    id INT PRIMARY KEY,
    entry_value VARCHAR(100) NOT NULL
);
INSERT IGNORE INTO entries (id, entry_value) VALUES (1, 'seed');
