-- 会话版本号（sys_user.token_version）。换绑微信 / 带绑定的密码登录时 +1。
--
-- 没有它，"换绑"只做到了一半：新微信能进来，但在旧微信上还留着的那张 token
-- 在过期前（默认 7 天）依旧畅通，等于锁换了、旧钥匙还能开。
-- 版本号随 token 一起签进 payload，拦截器每个请求比一次——与 status 判注销同一个位置，
-- 不额外往返，也不需要维护黑名单表。
ALTER TABLE sys_user ADD COLUMN token_version INTEGER NOT NULL DEFAULT 0;
