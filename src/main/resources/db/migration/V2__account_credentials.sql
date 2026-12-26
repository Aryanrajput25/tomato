ALTER TABLE users
  ADD COLUMN email VARCHAR(254) COLLATE utf8mb4_unicode_ci NULL,
  ADD COLUMN password_hash VARCHAR(100) NULL,
  ADD UNIQUE KEY account_email (email);
