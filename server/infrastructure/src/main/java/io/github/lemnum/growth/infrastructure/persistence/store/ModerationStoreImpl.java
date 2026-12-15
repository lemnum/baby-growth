package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.ModerationItem;
import io.github.lemnum.growth.application.port.ModerationStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.ModerationRow;
import io.github.lemnum.growth.infrastructure.persistence.mapper.ModerationMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link ModerationStore} 的实现：SQL 行 → 读模型。
 *
 * <p>唯一一处真正的工作是把 {@code rejected_sorts}（{@code "2,5"}）拆成
 * {@code List<Integer>}。拆完排序：{@code GROUP_CONCAT} 的输出顺序在 SQL 里没有保证，
 * 而前端按"第 2 张、第 5 张"念给用户听，顺序乱了会让人以为图的位置变了。
 */
@Component
public class ModerationStoreImpl implements ModerationStore {

    private final ModerationMapper mapper;

    public ModerationStoreImpl(ModerationMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<ModerationItem> page(String machineStatus, Long cursorTime, Long cursorId, int limit) {
        List<ModerationRow> rows = mapper.page(machineStatus, cursorTime, cursorId, limit);
        List<ModerationItem> items = new ArrayList<>(rows.size());
        for (ModerationRow row : rows) {
            items.add(toItem(row));
        }
        return items;
    }

    @Override
    public long count(String machineStatus) {
        return mapper.count(machineStatus);
    }

    @Override
    public Optional<ModerationItem> find(long diaryId) {
        return Optional.ofNullable(mapper.find(diaryId)).map(ModerationStoreImpl::toItem);
    }

    @Override
    public boolean decide(long diaryId, String status, long auditorId, String reason, long now) {
        return mapper.decide(diaryId, status, auditorId, reason, now) > 0;
    }

    private static ModerationItem toItem(ModerationRow row) {
        return new ModerationItem(row.diaryId(), row.familyId(), row.familyName(),
                row.childId(), row.childName(), row.authorUserId(), row.authorName(), row.postTime(),
                row.title(), row.textContent(), row.imageCount(), row.coverUrl(),
                row.machineStatus(), row.machineReason(),
                row.titleAuditStatus(), row.textAuditStatus(),
                parseSorts(row.rejectedSorts()), row.createdAt(), row.editCount());
    }

    /** 坏值不抛异常：一张图的 sort_no 解析失败不该让整个工作台打不开。 */
    private static List<Integer> parseSorts(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<Integer> sorts = new ArrayList<>();
        for (String part : csv.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                sorts.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException ignored) {
                // 跳过即可，见方法注释
            }
        }
        sorts.sort(Integer::compareTo);
        return sorts;
    }
}
