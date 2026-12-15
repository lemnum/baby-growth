package io.github.lemnum.growth.infrastructure.persistence.entity;

/**
 * 待审列表/详情的一行（持久层形状）。
 *
 * <p>与 {@code Views.ModerationItem} 几乎同形，只差一项：{@code rejectedSorts} 在 SQL 里是
 * {@code GROUP_CONCAT} 出来的字符串（{@code "2,5"}），到这里还是字符串，由 store 解析成
 * {@code List<Integer>}。MyBatis 没有内建的 "csv → List" 映射，为一个字段写 TypeHandler
 * 不如在这里停一站——转换逻辑只有一处，也好测。
 *
 * <p>为什么用 {@code GROUP_CONCAT} 而不是逐条日记再查一次图：列表一页 20 条，
 * 逐条查就是 20 次往返；一条聚合子查询在 {@code ux_image_sort(diary_id, sort_no)} 上是索引扫描。
 */
public record ModerationRow(long diaryId, long familyId, String familyName,
                            long childId, String childName,
                            long authorUserId, String authorName, long postTime,
                            String title, String textContent, int imageCount, String coverUrl,
                            String machineStatus, String machineReason,
                            String titleAuditStatus, String textAuditStatus,
                            String rejectedSorts,
                            long createdAt, int editCount) {
}
