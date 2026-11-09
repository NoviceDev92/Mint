-- Migration: V4__add_token_family_to_refresh_tokens.sql
-- Description: Adds family_id, used, and revoked columns to refresh_tokens for RFC 6819 Token Reuse Detection

ALTER TABLE refresh_tokens ADD COLUMN family_id UUID;

-- Backfill any existing refresh tokens to have family_id = id
UPDATE refresh_tokens SET family_id = id WHERE family_id IS NULL;

ALTER TABLE refresh_tokens ALTER COLUMN family_id SET NOT NULL;

ALTER TABLE refresh_tokens ADD COLUMN used BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE refresh_tokens ADD COLUMN revoked BOOLEAN NOT NULL DEFAULT FALSE;

-- Index on family_id for fast family-wide revocation during reuse detection
CREATE INDEX idx_refresh_tokens_family_id ON refresh_tokens(family_id);

