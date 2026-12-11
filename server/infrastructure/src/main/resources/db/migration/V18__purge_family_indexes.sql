-- ---------------------------------------------------------------------------
-- V18 清理链：给两张"按 family_id 删家庭"的表补索引
--
-- 起因：删家庭的遍历（FamilyPurger）与删宝宝的级联（ChildPurger）都按
--       family_id / child_id 批量置 deleted_seq，而 child_vaccination 与
--       growth_record 只有 child_id 上的索引。
--
-- 这不是"预留优化"，是一处说错了的注释：
--   V16 里写「family_id 冗余列：家庭统计与删家庭遍历不反查 child」，
--   V14 里写「冗余列：家庭级统计与删家庭不用反查 child」——
--   句子成立的前提是 family_id 上有索引，否则每次清理都是全表扫，
--   而 SQLite 是单写者：全表扫发生在写事务里，扫多久别人就等多久。
--
-- 只加两条，形态与 ix_file_family(family_id, status) 一致：
-- 前面是等值列，后面是"未删"的判定列，一次索引定位就能取到要改的那批。
-- ---------------------------------------------------------------------------

CREATE INDEX ix_vacc_family ON child_vaccination(family_id, deleted_seq);

CREATE INDEX ix_growth_family ON growth_record(family_id, deleted_seq);
