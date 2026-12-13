CREATE DATABASE IF NOT EXISTS album_store;
USE album_store;

CREATE TABLE IF NOT EXISTS albums (
                                      album_id VARCHAR(36) PRIMARY KEY,
    artist VARCHAR(255) NOT NULL,
    title VARCHAR(255) NOT NULL,
    year VARCHAR(16) NOT NULL,
    image_size INT NOT NULL,
    image_data MEDIUMBLOB NOT NULL,
    image_url VARCHAR(512) NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
