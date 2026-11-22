CREATE DATABASE algotrade_auth_db
    WITH 
    ENCODING = 'UTF8'
    LC_COLLATE = 'en_US.UTF-8'
    LC_CTYPE = 'en_US.UTF-8'
    TEMPLATE = template0;

-- user Table ----------------------

CREATE TABLE IF NOT EXISTS algotrade_auth_db.public.users (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(300) NOT NULL UNIQUE,
    password VARCHAR(500) NOT NULL,
    role VARCHAR(100) NOT NULL DEFAULT 'ROLE_USER',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    status VARCHAR(50) NOT NULL DEFAULT 'ACTV',
    CONSTRAINT users_status_check CHECK (status IN ('ACTV', 'ICTV', 'DELE', 'BLOCKED'))
);

-- Index on status for filtering active users
CREATE INDEX idx_users_status ON algotrade_auth_db.public.users(status);

-- refresh_tokens Table ---------------

CREATE TABLE IF NOT EXISTS algotrade_auth_db.public.refresh_tokens (
    id BIGSERIAL PRIMARY KEY,
    token_hash VARCHAR(500) NOT NULL UNIQUE,
    fk_user_id BIGINT NOT NULL,
    expiry_date TIMESTAMP NOT NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_refresh_token_user FOREIGN KEY (fk_user_id) REFERENCES users(id) ON DELETE CASCADE
);

-- Indexes
CREATE INDEX idx_refresh_tokens_user_id ON algotrade_auth_db.public.refresh_tokens(fk_user_id);
CREATE INDEX idx_refresh_tokens_expiry ON algotrade_auth_db.public.refresh_tokens(expiry_date);

-- broker_credentials table ---------------------

CREATE TABLE IF NOT EXISTS algotrade_auth_db.public.broker_credentials (
    id BIGSERIAL PRIMARY KEY,
    fk_user_id BIGINT NOT NULL,
    broker_name VARCHAR(50) NOT NULL,
    broker_api_config JSON NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTV',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_broker_user FOREIGN KEY (fk_user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT uq_broker_user UNIQUE (fk_user_id, broker_name),
	CONSTRAINT chk_broker_status CHECK (status IN ('ACTV', 'ICTV', 'DELE', 'BLOCKED'))
);

-- Index for fast lookup by user + status
CREATE INDEX idx_broker_user_status ON algotrade_auth_db.public.broker_credentials(fk_user_id, status);

-- email_templates Table -----------------------


CREATE TABLE algotrade_auth_db.public.email_templates (
    id BIGSERIAL PRIMARY KEY,
    code VARCHAR(100) NOT NULL UNIQUE,
    subject VARCHAR(255) NOT NULL,
    body TEXT NOT NULL,
    status VARCHAR(50) NOT NULL DEFAULT 'ACTV'
	);

-- Insert default templates
INSERT INTO algotrade_auth_db.public.email_templates (code, subject, body, status) VALUES
('REG_OTP', 'Your Login OTP',
'<!DOCTYPE html>
<html xmlns:th="http://www.thymeleaf.org">
<head><title>OTP</title></head>
<body>
  <h2>Your One-Time Password</h2>
  <p>Use the following OTP to complete your registration:</p>
  <h1 th:text="${otp}">123456</h1>
  <p>This code expires in <span th:text="${expiryMinutes}">5</span> minutes.</p>
</body>
</html>', 'ACTV');

INSERT INTO algotrade_auth_db.public.email_templates (code, subject, body, status) VALUES
('RESET_PWD', 'Password Reset Token',
'<!DOCTYPE html>
<html xmlns:th="http://www.thymeleaf.org">
<head><title>Reset Password</title></head>
<body>
  <h2>Password Reset Request</h2>
  <p>Use the following token to reset your password:</p>
  <h1 th:text="${token}">654321</h1>
  <p>This token expires in <span th:text="${expiryMinutes}">15</span> minutes.</p>
</body>
</html>', 'ACTV');




