-- ---------------------------------------------------------------------------
-- V12 宝宝档案：待删除状态
--
-- 点删除不再立刻把档案移出家庭：先挂上 pending_delete_at 与 purge_at（7 天后），
-- 期间全家可读、谁都不能写，创建者随时可以撤销。到期后由后台任务把档案按原来的
-- softDelete 口径删掉，并级联清绑定与称谓。
--
-- 三个字段分开的理由：
-- - pending_delete_at 是"进入待删除"的事实，也是撤销 CAS 的条件；
-- - purge_at 在申请时快照写入，不在查询时现算——否则改一次时钟/规则，
--   昨天申请的那批会瞬间到期，用户来不及撤销；
-- - pending_delete_by 留作审计，谁点的删除要能查得到。
-- ---------------------------------------------------------------------------

ALTER TABLE child ADD COLUMN pending_delete_at INTEGER;
ALTER TABLE child ADD COLUMN pending_delete_by INTEGER;
ALTER TABLE child ADD COLUMN purge_at         INTEGER;

-- 只索引"待删除且还没真删"的行：正常档案不需要付这个索引的写入代价
CREATE INDEX ix_child_pending_purge ON child(purge_at)
    WHERE deleted_seq = 0 AND pending_delete_at IS NOT NULL;
