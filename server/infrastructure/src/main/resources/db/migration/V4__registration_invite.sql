-- 注册邀请（平台级）+ 3 项配置。与家庭邀请无关：注册归注册，入家归入家。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

CREATE TABLE registration_invite (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  code         TEXT    NOT NULL,               -- 8 位，去混淆字符集（无 0O1IL）
  channel      TEXT    NOT NULL,               -- code|phone|email|admin
  target_value TEXT,                           -- phone/email 时绑定该值；code/admin 时为 NULL
  max_uses     INTEGER NOT NULL DEFAULT 1,
  used_count   INTEGER NOT NULL DEFAULT 0,
  status       TEXT    NOT NULL DEFAULT 'pending',  -- pending|revoked（过期由 expire_at 现算）
  expire_at    INTEGER NOT NULL,
  created_by   INTEGER NOT NULL,
  created_at   INTEGER NOT NULL,
  deleted_seq  INTEGER NOT NULL DEFAULT 0,
  deleted_at   INTEGER
);

-- 码唯一：删除后释放
CREATE UNIQUE INDEX ux_reg_invite_code   ON registration_invite(code, deleted_seq);
CREATE INDEX        ix_reg_invite_status ON registration_invite(status, expire_at)
                                         WHERE deleted_seq = 0;
-- 按绑定值查：phone/email 渠道要判"这个手机号是不是被邀请过"
CREATE INDEX        ix_reg_invite_target ON registration_invite(channel, target_value)
                                         WHERE target_value IS NOT NULL;

-- 谁用了这个码。可多次使用的码必须能查出"都谁进来了"
CREATE TABLE registration_invite_use (
  id        INTEGER PRIMARY KEY AUTOINCREMENT,
  invite_id INTEGER NOT NULL,
  user_id   INTEGER NOT NULL,
  used_at   INTEGER NOT NULL
);

-- 同一个人用同一个码只能留一条
CREATE UNIQUE INDEX ux_reg_invite_use ON registration_invite_use(invite_id, user_id);

INSERT INTO system_config (config_key, config_value, value_type, remark, updated_at) VALUES
 ('registration_invite_channels',  'code', 'string', '注册邀请可用途径，逗号分隔：code|phone|email', 0),
 ('registration_invite_ttl_hours', '24',   'int',    '注册邀请有效期（小时）', 0),
 ('registration_invite_max_uses',  '1',    'int',    '单个邀请码最多可使用次数', 0);
