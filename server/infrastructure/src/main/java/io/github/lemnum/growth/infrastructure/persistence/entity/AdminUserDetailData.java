package io.github.lemnum.growth.infrastructure.persistence.entity;

/**
 * {@code sys_user} 详情页的标量部分。
 *
 * <p>为什么不让 MyBatis 直接映射 {@code Views.AdminUserDetailView}：那个 record 里还有
 * 角色与家庭两个 List，构造器映射表达不了集合。拆成"标量表这一行 + 两次按需查询"，
 * 比让 Mapper 返回 Map 再由用例层强转要清楚得多。
 */
public record AdminUserDetailData(long id, String username, String nickname, String status,
                                  String registerSource, long registeredAt, Long activatedAt,
                                  Long lastLoginAt, String phone, boolean hasPassword,
                                  boolean wechatBound, boolean isAdmin, boolean lastAdmin,
                                  boolean self) {
}
