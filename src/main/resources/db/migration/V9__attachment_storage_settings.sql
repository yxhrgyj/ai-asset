-- 存储位置只追加：切换 NAS 后，旧附件仍通过原位置读取。
-- 不更新 asset_files，保持已发布版本的不可变约束。
CREATE TABLE attachment_storage_locations (
  id         UUID PRIMARY KEY,
  root_path  TEXT NOT NULL CHECK (length(root_path) BETWEEN 1 AND 2048),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 未配置时沿用 app.storage.root。第一次保存时固定旧附件根目录。
CREATE TABLE attachment_storage_settings (
  id                 SMALLINT PRIMARY KEY CHECK (id = 1),
  active_location_id UUID NOT NULL REFERENCES attachment_storage_locations(id),
  legacy_root_path   TEXT NOT NULL,
  updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_by         UUID REFERENCES users(id) ON DELETE SET NULL
);
