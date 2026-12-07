-- 手机号自助注册开关（system_config.phone_register_open）：默认开，与静默登录建号互不影响。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- 手机号自助注册开关。与 registration_open 分开：后者管静默登录时直接建号，
-- 它管"手机号验证通过后能不能建号"。小程序里建号只走手机号或邀请码，静默登录永不建号。
INSERT INTO system_config (config_key, config_value, value_type, remark, updated_at)
VALUES ('phone_register_open', 'true', 'bool', '手机号自助注册开关，不影响静默登录', 0)
ON CONFLICT(config_key) DO NOTHING;
