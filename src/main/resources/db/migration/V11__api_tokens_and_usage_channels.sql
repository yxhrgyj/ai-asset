CREATE TABLE api_tokens (
  id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id      UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name         TEXT        NOT NULL CHECK (length(trim(name)) > 0),
  token_prefix TEXT        NOT NULL CHECK (token_prefix ~ '^aia_[A-Za-z0-9_-]{8}$'),
  token_hash   TEXT        NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
  scopes       TEXT[]      NOT NULL DEFAULT '{assets:read,projects:read,mcp:read}',
  expires_at   TIMESTAMPTZ,
  last_used_at TIMESTAMPTZ,
  revoked_at   TIMESTAMPTZ,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT api_tokens_scopes_valid CHECK (
    cardinality(scopes) > 0
    AND array_position(scopes, NULL) IS NULL
    AND scopes <@ ARRAY['assets:read','assets:publish','projects:read','mcp:read']::TEXT[]
  )
);

CREATE INDEX api_tokens_user_idx ON api_tokens(user_id, created_at DESC);
CREATE INDEX api_tokens_active_hash_idx ON api_tokens(token_hash) WHERE revoked_at IS NULL;

ALTER TABLE asset_downloads
  ADD COLUMN channel TEXT NOT NULL DEFAULT 'WEB' CHECK (channel IN ('WEB', 'CLI', 'MCP')),
  ADD COLUMN target_tool TEXT;

CREATE INDEX asset_downloads_channel_idx ON asset_downloads(channel, downloaded_at DESC);
