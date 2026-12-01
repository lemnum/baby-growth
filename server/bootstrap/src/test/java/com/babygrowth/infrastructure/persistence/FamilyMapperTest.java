package com.babygrowth.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.babygrowth.infrastructure.persistence.entity.FamilyEntity;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMapper;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * MyBatis-Plus 骨架的集成测试，跑在 H2（PostgreSQL 兼容模式）上。
 *
 * <p>覆盖四件事：BaseMapper 的 CRUD、审计字段自动填充、XML 手写 SQL、分页拦截器。
 * 这四样正好是 native 镜像里最容易踩坑的地方，所以先在这里钉住行为。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class FamilyMapperTest {

    @Autowired
    private FamilyMapper familyMapper;

    @Test
    @DisplayName("insert：雪花 ID 与审计字段自动填充")
    void insertFillsIdAndAuditFields() {
        FamilyEntity family = newFamily("小满的家", "XM0001");

        assertThat(familyMapper.insert(family)).isEqualTo(1);
        assertThat(family.getId()).isNotNull();

        FamilyEntity saved = familyMapper.selectById(family.getId());
        assertThat(saved.getCreateTime()).isNotNull();
        assertThat(saved.getUpdateTime()).isNotNull();
        assertThat(saved.getDeleted()).isZero();
    }

    @Test
    @DisplayName("XML 手写 SQL：按名字模糊查询")
    void xmlStatementFindsRowsByNameLike() {
        familyMapper.insert(newFamily("小满的家", "XM0001"));
        familyMapper.insert(newFamily("团团的家", "TT0002"));

        List<FamilyEntity> matched = familyMapper.selectByNameLike("小满");

        assertThat(matched).hasSize(1);
        assertThat(matched.getFirst().getName()).isEqualTo("小满的家");
    }

    @Test
    @DisplayName("分页拦截器：selectPage 生成 LIMIT/OFFSET 并回填 total")
    void paginationInterceptorAppliesLimitAndCounts() {
        familyMapper.insert(newFamily("家庭 A", "FA0001"));
        familyMapper.insert(newFamily("家庭 B", "FB0002"));
        familyMapper.insert(newFamily("家庭 C", "FC0003"));

        Page<FamilyEntity> page = familyMapper.selectPage(
                new Page<>(1, 2),
                Wrappers.<FamilyEntity>lambdaQuery().orderByAsc(FamilyEntity::getId));

        assertThat(page.getTotal()).isEqualTo(3);
        assertThat(page.getRecords()).hasSize(2);
    }

    @Test
    @DisplayName("逻辑删除：deleteById 只把 deleted 置 1，查询自动过滤")
    void logicDeleteKeepsRowButHidesIt() {
        FamilyEntity family = newFamily("要删的家", "DL0001");
        familyMapper.insert(family);

        familyMapper.deleteById(family.getId());

        assertThat(familyMapper.selectById(family.getId())).isNull();
        assertThat(familyMapper.selectCount(null)).isZero();
    }

    private FamilyEntity newFamily(String name, String inviteCode) {
        FamilyEntity family = new FamilyEntity();
        family.setName(name);
        family.setInviteCode(inviteCode);
        family.setCreatedBy(1001L);
        return family;
    }
}
