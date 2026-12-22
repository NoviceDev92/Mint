-- Migration: V6__hash_refresh_tokens.sql
-- Description: Store only a SHA-256 hash of each refresh token, never the token itself.
-- A leaked database dump then contains nothing an attacker can present to /api/v1/auth/refresh.
-- Existing rows are hashed in place, so sessions that are already logged in keep working:
-- the server hashes the incoming token the same way before looking it up.

ALTER TABLE refresh_tokens RENAME COLUMN token TO token_hash;

UPDATE refresh_tokens
SET token_hash = encode(sha256(convert_to(token_hash, 'UTF8')), 'hex');

ALTER TABLE refresh_tokens RENAME CONSTRAINT uq_refresh_tokens_token TO uq_refresh_tokens_token_hash;
ALTER INDEX idx_refresh_tokens_token RENAME TO idx_refresh_tokens_token_hash;
