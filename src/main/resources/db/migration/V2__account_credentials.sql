ALTER TABLE users
  ADD COLUMN email VARCHAR(254),
  ADD COLUMN password_hash VARCHAR(100);
CREATE UNIQUE INDEX account_email ON users (lower(email));
