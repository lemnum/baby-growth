package io.github.lemnum.growth.common.domain.family

/**
 * 家庭聚合仓储（领域端口）。
 *
 * <p>读路径仍保留现有 Store 视图查询（我的家庭列表、成员列表、权限矩阵等）；
 * 本端口只服务写路径：加载聚合 → 聚合行为 → 保存（翻译为带 CAS 的既有写语句）。
 */
interface FamilyRepository {

    /**
     * 创建家庭：建家庭行 → 建 owner 成员行 → 回填 `owner_member_id` → 整份拷贝角色与权限模板。
     * 模板拷贝 0 行视为数据异常（9001）。
     */
    fun create(name: String, ownerUserId: Long, maxMembers: Int, now: Long): Long

    /** 加载聚合（生命周期 + 成员）；家庭不存在（或已逻辑删除）返回 null。 */
    fun find(familyId: Long): Family?

    /** 按序落库聚合记录的全部写指令；任一 CAS 影响 0 行抛领域异常回滚。 */
    fun save(family: Family)

    /** 空家庭判定（无日记、无宝宝档案、无其他成员），用于跳过冷静期。 */
    fun isEmptyFamily(familyId: Long): Boolean
}
