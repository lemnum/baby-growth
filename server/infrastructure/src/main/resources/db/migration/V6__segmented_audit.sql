-- 分段审核状态：标题、正文、单张图各记一份，diary.audit_status 退化为聚合值。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- 标题与正文分开记。空内容不参与审核，默认 pass —— 没写东西就没有"没过"这回事
ALTER TABLE diary ADD COLUMN title_audit_status TEXT NOT NULL DEFAULT 'pass';
ALTER TABLE diary ADD COLUMN title_audit_reason TEXT;
ALTER TABLE diary ADD COLUMN text_audit_status  TEXT NOT NULL DEFAULT 'pass';
ALTER TABLE diary ADD COLUMN text_audit_reason  TEXT;

-- 单张图的审核结论。默认 pass 是给存量行（含头像）的：它们从来没有被逐张判过，
-- 标成 auditing 会让所有老日记看起来"永远卡在待审"
ALTER TABLE file_asset ADD COLUMN audit_status TEXT NOT NULL DEFAULT 'pass';
ALTER TABLE file_asset ADD COLUMN audit_reason TEXT;

-- 评论只有一段文本，状态用已有的 status 列（normal/auditing/reject），这里只补原因
ALTER TABLE diary_comment ADD COLUMN audit_reason TEXT;

-- 存量回填：非 pass 的日记把总状态抄到标题/正文两项。
-- 拆不出"当时到底是哪一项被驳回"，但从用户视角，两段都还没确定通过，标成 reject 才不误导
UPDATE diary
   SET title_audit_status = CASE WHEN title IS NULL OR title = '' THEN 'pass' ELSE audit_status END,
       title_audit_reason = CASE WHEN title IS NULL OR title = '' THEN NULL ELSE audit_reject_reason END,
       text_audit_status  = CASE WHEN text_content IS NULL OR text_content = '' THEN 'pass' ELSE audit_status END,
       text_audit_reason  = CASE WHEN text_content IS NULL OR text_content = '' THEN NULL ELSE audit_reject_reason END
 WHERE audit_status <> 'pass';

-- 补审任务按这个扫"堆着的待审"。部分索引：正常情况下表里只有个位数行命中。
-- 名字不能叫 ix_diary_auditing —— V1 已经有同名索引（建在 created_at 上），重名会直接让迁移失败
CREATE INDEX ix_diary_pending_audit ON diary(audit_status)
    WHERE audit_status = 'auditing' AND deleted_seq = 0;
