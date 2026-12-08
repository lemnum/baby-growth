-- ---------------------------------------------------------------------------
-- V11 宝宝头像/背景 + 展示顺序
--
-- avatar_file_id 在 V1 就有列，但没有任何接口写它、没有视图读它——这次补上写入与
-- 展示链路，并加一列背景图。两列都只存 file_asset.id，图片本体仍在相册里。
--
-- sort_order 与 birth_order 分开：后者是"第几个宝宝"的稳定标识（改名、拖动都不动），
-- 前者才是列表里可以拖动的展示顺序。存量按 birth_order 回填，用户无感知。
-- ---------------------------------------------------------------------------

ALTER TABLE child ADD COLUMN background_file_id INTEGER;
ALTER TABLE child ADD COLUMN sort_order        INTEGER NOT NULL DEFAULT 0;

UPDATE child SET sort_order = birth_order WHERE sort_order = 0;

CREATE INDEX ix_child_sort ON child(family_id, deleted_seq, sort_order);
