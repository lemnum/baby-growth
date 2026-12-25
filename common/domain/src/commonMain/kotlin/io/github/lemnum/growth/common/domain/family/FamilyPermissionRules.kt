package io.github.lemnum.growth.common.domain.family

/**
 * 家庭权限规则：可配置的权限清单、单点判定链、能力集计算。
 *
 * <p>判定顺序（[switchAllows] 与 [capabilities] 必须同序，否则会出现"按钮亮着但点了 403"）：
 * 1. 创建者短路：恒有全部权限，不查配置表；
 * 2. 读本家庭的格子；
 * 3. 缺格时按角色模板兜底；
 * 4. 都没有 → 拒绝。
 *
 * <p>**不能折叠成"不是 parent 就按 kid 算"**：加入亲友之后那样写会让亲友继承 kid 的默认权限
 * （`diary.post` 默认开），变成静默越权。
 */
object FamilyPermissionRules {

    /** 家庭内可配置的 8 项权限：配置页渲染、入参校验与能力集计算的唯一来源。 */
    @JvmField
    val SWITCHABLE_PERMS: List<String> = listOf(
        "child.edit", "growth.edit", "vaccine.edit", "diary.post", "diary.comment", "diary.like",
        "diary.delete.own", "comment.delete.own",
    )

    /**
     * 单点权限判定。
     *
     * @param owner    是否创建者（true 直接放行）
     * @param cell     本家庭该角色 × 权限格的配置值（缺失为 null）
     * @param template 角色模板默认值（缺失为 null）
     */
    @JvmStatic
    @JvmOverloads
    fun switchAllows(owner: Boolean, cell: Boolean?, template: Boolean? = null): Boolean {
        if (owner) {
            return true
        }
        if (cell != null) {
            return cell
        }
        return template ?: false
    }

    /**
     * 计算一个家庭角色的全部开关能力集。
     *
     * @param cells    `role|perm` → 本家庭格子，可为 null（该家庭没取到任何格子）
     * @param template `role|perm` → 模板默认值
     * @return 每项权限的最终值 + 缺格数量（交给调用方汇总告警）
     */
    @JvmStatic
    fun capabilities(owner: Boolean, role: String, cells: Map<String, Boolean>?,
                     template: Map<String, Boolean>): CapabilityResolution {
        if (owner) {
            return CapabilityResolution(SWITCHABLE_PERMS.associateWith { true }, 0)
        }
        val prefix = "$role|"
        val allows = LinkedHashMap<String, Boolean>(SWITCHABLE_PERMS.size)
        var missing = 0
        for (perm in SWITCHABLE_PERMS) {
            val key = prefix + perm
            val cell = cells?.get(key)
            val value = if (cell != null) {
                cell
            } else {
                missing++
                template[key] ?: false
            }
            allows[perm] = value
        }
        return CapabilityResolution(allows, missing)
    }
}

/** 能力集计算结果：8 项权限最终值 + 缺格数。 */
data class CapabilityResolution(
    val allows: Map<String, Boolean>,
    val missingCells: Int,
)
