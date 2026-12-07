-- 会话版本号（sys_user.token_version）：换绑微信时 +1，签发前就存在的那批 token 立刻作废。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- 会话版本号。换绑微信 / 带绑定的密码登录时 +1，值同时签进 token payload。
-- 没有它，"换绑"只做到一半：新微信能进来，旧微信手上那张 token 在过期前（默认 7 天）还能用。
ALTER TABLE sys_user ADD COLUMN token_version INTEGER NOT NULL DEFAULT 0;
