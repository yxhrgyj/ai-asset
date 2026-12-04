ALTER TABLE assets DROP CONSTRAINT assets_type_check;
ALTER TABLE assets
  ADD CONSTRAINT assets_type_check CHECK (type IN ('RULE', 'SKILL', 'DOCUMENT', 'MCP_CONFIG')),
  ADD COLUMN compatible_tools TEXT[] NOT NULL DEFAULT '{trae}',
  ADD COLUMN recommended_models TEXT[] NOT NULL DEFAULT '{}',
  ADD COLUMN usage_example TEXT;

CREATE INDEX assets_compatible_tools_idx ON assets USING gin(compatible_tools);

CREATE TABLE project_assets (
  id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id       UUID        NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  asset_id         UUID        NOT NULL REFERENCES assets(id) ON DELETE RESTRICT,
  asset_version_id UUID        NOT NULL REFERENCES asset_versions(id) ON DELETE RESTRICT,
  enabled          BOOLEAN     NOT NULL DEFAULT true,
  added_by         UUID        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX project_assets_uk ON project_assets(project_id, asset_id);
CREATE INDEX project_assets_version_idx ON project_assets(asset_version_id);

CREATE FUNCTION trg_project_asset_valid()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
  v_status TEXT;
  v_asset_id UUID;
  v_type TEXT;
BEGIN
  SELECT av.status, av.asset_id, a.type
    INTO v_status, v_asset_id, v_type
    FROM asset_versions av
    JOIN assets a ON a.id = av.asset_id
   WHERE av.id = NEW.asset_version_id
     FOR SHARE OF av, a;

  IF NOT FOUND THEN
    RAISE EXCEPTION '资产版本不存在：%', NEW.asset_version_id
      USING ERRCODE = 'foreign_key_violation';
  END IF;
  IF v_asset_id <> NEW.asset_id THEN
    RAISE EXCEPTION 'asset_id 与 asset_version_id 不匹配'
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  IF v_type = 'RULE' THEN
    RAISE EXCEPTION 'RULE 类型资产请使用 project_rules 表绑定'
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  IF v_status NOT IN ('PUBLISHED', 'DEPRECATED') THEN
    RAISE EXCEPTION '项目只能选用已发布或已弃用的版本，当前为 %', v_status
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER project_asset_valid
  BEFORE INSERT OR UPDATE ON project_assets
  FOR EACH ROW EXECUTE FUNCTION trg_project_asset_valid();

-- 资产类型还可以通过元数据编辑修改，已绑定的套件项不能变成规则。
CREATE INDEX project_assets_asset_idx ON project_assets(asset_id);

CREATE FUNCTION trg_project_asset_keep_type()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.type = 'RULE' AND OLD.type <> 'RULE'
     AND EXISTS (SELECT 1 FROM project_assets WHERE asset_id = NEW.id) THEN
    RAISE EXCEPTION '项目已绑定此套件资产，请先解除绑定再改为 RULE'
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER project_asset_keep_type
  BEFORE UPDATE OF type ON assets
  FOR EACH ROW EXECUTE FUNCTION trg_project_asset_keep_type();
