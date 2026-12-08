-- 家庭名称：本地敏感词过滤 + 每天一次改名。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- 改名时间。NULL = 从未改过名（新家庭），此时允许改名；
-- 非 NULL 时按东八区自然日比较：同一天里已经改过就拦（403/3019）。
-- 建家庭不算"改名"，所以 createFamily 不写这一列，新家庭当天就能改一次。
ALTER TABLE family ADD COLUMN name_changed_at INTEGER;

-- 敏感词表。逗号分隔，管理员可直接改 config_value 增删词，不需要发版。
-- 空串 = 不过滤（本地/压测环境可以关掉）。
INSERT INTO system_config (config_key, config_value, value_type, remark, updated_at)
VALUES ('family_name_banned_words',
        '傻逼,煞笔,操你,妈的,去死,加微信,加v,代开发票,博彩,赌博,色情',
        'string', '家庭名称敏感词，逗号分隔，命中即拒', 0);
