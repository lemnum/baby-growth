package io.github.lemnum.growth.common.domain.vaccination

/**
 * 接种表中参与顺序约束的最小领域视图：剂次号 + 状态。
 *
 * <p>只带顺序约束需要的两个字段，不把整行持久化模型（名称、日期、来源…）拖进领域层。
 */
data class VaccinationDose(
    val doseNo: Int,
    val status: String,
)

/**
 * 剂次顺序约束：**同组内，已接种必须永远是连续前缀**。
 *
 * <p>这是接种模块唯一一条跨行不变量，也是唯一一个值得单独成类的东西——
 * 它有两个方向，而只要有一个方向漏了，表里就会出现"第 1 剂未接种、第 3 剂已接种"这种
 * 谁也解释不了的接种史：
 *
 * | 动作 | 检查 | 为什么 |
 * |---|---|---|
 * | 标记第 k 剂已接种 | `doseNo < k` 的行必须全部 `done` 或 `skipped` | 不知道前几剂打没打就记第 k 剂，等于承认"接种史有洞" |
 * | 撤销第 k 剂 | `doseNo > k` 的行不能有 `done` | 只管前进不管后退，会得到"第 1 剂被撤、第 2/3 剂还绿着"的倒挂 |
 *
 * <p><b>三条不能省的规则：</b>
 * 1. **分组只看 `group_key`**。同一套方案被加两次是允许的（换牌子继续打、两地各记一份），
 *    按 `scheme_id` 分组会让"第 2 组第 1 剂"永远卡在"第 1 组第 4 剂还没打"上。
 * 2. **`skipped` 算"已处理"**。跳过不是接种，但它表示"这一剂不打了"，该轮到下一剂了。
 *    把它算成"没处理"会让家长永远打不了后面那针。
 * 3. **调用方必须传全量同组行（含 skipped）**。列表出参可以隐藏不接种项，
 *    这条校验不行——两件事不能共用一个过滤条件。
 *
 * <p><b>并发边界</b>：这里读的是**提交那一刻**的同组状态。两个人同时把第 1 剂和第 2 剂
 * 标成已接种，第 2 剂那次可能读到"第 1 剂还是 pending"而被拒——这是可接受的（重试即可）。
 */
object VaccinationOrderPolicy {

    /** 视为"这一剂已经处理过了"的状态：已接种，或明确不打。 */
    fun handled(status: String): Boolean = status == "done" || status == "skipped"

    /**
     * 前进检查：标记第 [doseNo] 剂之前，同组更小的剂次是否都处理过。
     *
     * @param doses 同组的**全部**未删行（含 `skipped`），顺序不限
     * @return 第一个没处理的剂次；全处理过则 null。**只报第一个**——
     *         一次列出三个缺口，用户仍然只能先处理第一个，多列只是噪音
     */
    @JvmStatic
    fun firstGap(doses: List<VaccinationDose>, doseNo: Int): VaccinationDose? =
        doses.filter { it.doseNo < doseNo && !handled(it.status) }
            .minByOrNull { it.doseNo }

    /**
     * 逆向检查：撤销第 [doseNo] 剂之前，同组后面是否已经有已接种的剂次。
     *
     * @return 后面最小的那条 `done`；没有则 null。报最小的那条，
     *         因为从后往前撤是用户唯一能走通的路
     */
    @JvmStatic
    fun doneAfter(doses: List<VaccinationDose>, doseNo: Int): VaccinationDose? =
        doses.filter { it.doseNo > doseNo && it.status == "done" }
            .minByOrNull { it.doseNo }

    /**
     * 这一行是否满足"可以标记已接种"：前面的剂次都处理过。
     *
     * <p>列表里的 `canRecord` 与写接口的校验共用这一处判断，否则"按钮是亮的、点了报错"
     * 或者"按钮灰着、接口其实能过"这两种漂移迟早会出现。
     */
    @JvmStatic
    fun prefixClear(doses: List<VaccinationDose>, doseNo: Int): Boolean =
        firstGap(doses, doseNo) == null

    /** 这一行是否满足"可以撤销"：同组后面没有已接种的剂次。 */
    @JvmStatic
    fun nothingDoneAfter(doses: List<VaccinationDose>, doseNo: Int): Boolean =
        doneAfter(doses, doseNo) == null
}
