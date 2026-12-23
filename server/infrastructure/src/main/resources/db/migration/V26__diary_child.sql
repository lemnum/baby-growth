-- ---------------------------------------------------------------------------
-- V26 日记关联多个宝宝（diary_child）
--
-- 需求：发一条日记时可以勾选多个宝宝，发送后在每个被选中宝宝的首页时间轴都能看到。
--
-- 方案：一条日记仍然只有一行 diary（内容 / 图片 / 点赞 / 评论 / 审核 / 恢复都保持一份），
-- 新增 diary_child 多对多关联表记录"这条日记写给哪些宝宝"。
--
--   - diary.child_id 保留为「主归属」派生缓存列：恒等于 is_primary = 1 那条关联的 child_id，
--     只在新建 / 改关联 / 删除宝宝改派主归属时同步维护，供老客户端兼容与通知/审核默认展示读取；
--   - 所有按宝宝过滤的查询（时间轴、搜索、日历、那年今天、相册）改为 EXISTS 关联表，
--     不使用 JOIN，避免一条日记关联多个宝宝时分页放大、计数翻倍；
--   - deleted_seq 统一口径：0 有效，删除写自身 id（配合唯一索引允许同一 (diary_id, child_id)
--     在解除关联后重新关联）；
--   - family_id 冗余存一列：校验同家庭 + 家庭整体删除时不必反查 diary。
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS diary_child (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  diary_id    INTEGER NOT NULL,
  family_id   INTEGER NOT NULL,
  child_id    INTEGER NOT NULL,
  is_primary  INTEGER NOT NULL DEFAULT 0,
  created_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0
);

-- 按宝宝查日记：所有时间轴 / 归档 / 相册过滤的入口
CREATE INDEX IF NOT EXISTS ix_diary_child_child
  ON diary_child(child_id, deleted_seq, diary_id);

-- 按日记查关联宝宝：详情、编辑替换关联、删除宝宝级联
CREATE UNIQUE INDEX IF NOT EXISTS ux_diary_child_diary_child
  ON diary_child(diary_id, child_id, deleted_seq);

-- 存量回填：历史单归属日记自然变成「1 条日记 1 条主关联」，零行为变化。
INSERT INTO diary_child (diary_id, family_id, child_id, is_primary, created_at, deleted_seq)
SELECT d.id, d.family_id, d.child_id, 1, d.created_at, 0
FROM diary d;

-- 自检 1：每条日记恰好有一条有效主关联
CREATE TEMP TABLE IF NOT EXISTS _assert_diary_child (v INTEGER NOT NULL CHECK (v = 0));
INSERT INTO _assert_diary_child (v)
SELECT ABS((SELECT COUNT(*) FROM diary)
           - (SELECT COUNT(*) FROM diary_child WHERE deleted_seq = 0 AND is_primary = 1));
DROP TABLE _assert_diary_child;
