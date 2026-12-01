-- 系统配置默认值。改这些值属于运营动作，不走迁移。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

INSERT INTO system_config (config_key, config_value, value_type, remark, updated_at) VALUES
 ('registration_open',           'false', 'bool', '自助注册开关', 0),
 ('default_family_limit_normal', '1',     'int',  '普通用户默认家庭配额', 0),
 ('default_family_limit_member', '3',     'int',  '会员默认家庭配额', 0),
 ('max_family_members',          '20',    'int',  '家庭人数上限', 0),
 ('file_retention_days',         '30',    'int',  '回收站保留天数，下限 7', 0),
 ('family_purge_delay_days',     '7',     'int',  '家庭删除冷静期，7-30', 0),
 ('sms_interval_seconds',        '60',    'int',  '同号发送间隔', 0),
 ('sms_daily_per_phone',         '5',     'int',  '同号 24h 上限', 0),
 ('sms_hourly_per_ip',           '10',    'int',  '同 IP 小时上限', 0),
 ('sms_daily_total_alert',       '500',   'int',  '全站日上限，触发告警', 0);
