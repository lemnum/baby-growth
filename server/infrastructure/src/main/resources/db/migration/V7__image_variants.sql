-- 图片展示副本：preview（详情）/ thumb（列表）的路径与 URL，以及生成重试计数。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- 两档展示副本的路径与 URL。NULL = 还没生成（或生成失败），
-- 读侧按 thumb → preview → 原图 回退，前端不需要判空
ALTER TABLE file_asset ADD COLUMN preview_path TEXT;
ALTER TABLE file_asset ADD COLUMN preview_url  TEXT;
ALTER TABLE file_asset ADD COLUMN thumb_path   TEXT;
ALTER TABLE file_asset ADD COLUMN thumb_url    TEXT;

-- 生成尝试次数：失败就一直是 NULL，扫描每轮都会重新捞到同一批 —— 无限重试是 CPU 黑洞，
-- 一次都不重试又会让"临时失败"永久缺图。3 次足够把两者分开
ALTER TABLE file_asset ADD COLUMN variant_attempts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE file_asset ADD COLUMN variant_error TEXT;

-- 补生成任务按这个扫"还没有缩略图"的行。部分索引：正常稳态下只有个位数命中
CREATE INDEX ix_file_variant_pending ON file_asset(id)
    WHERE status = 'normal' AND thumb_path IS NULL;
