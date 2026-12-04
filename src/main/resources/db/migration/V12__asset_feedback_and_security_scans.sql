-- 1. 资产反馈、有用评价与失效上报
CREATE TABLE asset_feedbacks (
  id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  asset_id         UUID        NOT NULL REFERENCES assets(id) ON DELETE CASCADE,
  asset_version_id UUID        REFERENCES asset_versions(id) ON DELETE SET NULL,
  user_id          UUID        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  kind             TEXT        NOT NULL CHECK (kind IN ('UPVOTE', 'COMMENT', 'OUTDATED_REPORT')),
  content          TEXT,
  status           TEXT        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED')),
  resolved_by      UUID        REFERENCES users(id) ON DELETE SET NULL,
  resolved_at      TIMESTAMPTZ,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT asset_feedbacks_content_check
    CHECK (kind = 'UPVOTE' OR (content IS NOT NULL AND length(trim(content)) > 0))
);

-- 每位用户对同一资产只能点一次“有用”
CREATE UNIQUE INDEX asset_feedbacks_upvote_uk
  ON asset_feedbacks(asset_id, user_id) WHERE kind = 'UPVOTE';
CREATE INDEX asset_feedbacks_asset_idx
  ON asset_feedbacks(asset_id, created_at DESC);
CREATE INDEX asset_feedbacks_open_reports_idx
  ON asset_feedbacks(asset_id) WHERE kind = 'OUTDATED_REPORT' AND status = 'OPEN';

-- 2. 发布前静态安全扫描记录
CREATE TABLE asset_security_scans (
  id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  asset_version_id UUID        NOT NULL REFERENCES asset_versions(id) ON DELETE CASCADE,
  result           TEXT        NOT NULL CHECK (result IN ('PASS', 'WARN', 'BLOCK')),
  -- findings JSON 数组：[{severity, ruleId, filePath, line, message}]
  findings         JSONB       NOT NULL DEFAULT '[]'::jsonb,
  scanned_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX asset_security_scans_version_idx
  ON asset_security_scans(asset_version_id, scanned_at DESC);
