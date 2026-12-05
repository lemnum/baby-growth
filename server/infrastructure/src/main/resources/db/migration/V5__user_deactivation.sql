-- 注销申请时间（sys_user.disabled_at）。注销 = 软停用，不删数据。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- 注销（自助停用）时间。status='disabled' 只说明"现在不能用"，
-- 而"十五个工作日内删除数据"需要一个可查的起点；NULL = 从未申请过注销
ALTER TABLE sys_user ADD COLUMN disabled_at INTEGER;

-- 清理任务按这个列扫"到期该删的账号"
CREATE INDEX ix_user_disabled ON sys_user(disabled_at)
                            WHERE disabled_at IS NOT NULL AND deleted_seq = 0;
