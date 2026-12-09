-- Run once as root in MySQL Workbench.
-- Replace DOI_MAT_KHAU_NAY with your own password BEFORE running, and never commit that password.

CREATE DATABASE IF NOT EXISTS securechat CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE IF NOT EXISTS securechat_test CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE USER IF NOT EXISTS 'chatapp'@'localhost' IDENTIFIED BY 'DOI_MAT_KHAU_NAY';

GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, INDEX, REFERENCES
  ON securechat.* TO 'chatapp'@'localhost';

-- The tests drop and recreate tables and alter a column, so they also need ALTER and DROP.
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, INDEX, REFERENCES, ALTER, DROP
  ON securechat_test.* TO 'chatapp'@'localhost';
