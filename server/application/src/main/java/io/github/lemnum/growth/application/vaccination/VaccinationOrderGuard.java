package io.github.lemnum.growth.application.vaccination;

import io.github.lemnum.growth.application.model.Views.VaccinationRow;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 剂次顺序约束：<b>同组内，已接种必须永远是连续前缀</b>。
 *
 * <p>这是本模块唯一一条跨行不变量，也是唯一一个值得单独成类的东西——
 * 它有两个方向，而只要有一个方向漏了，表里就会出现"第 1 剂未接种、第 3 剂已接种"这种
 * 谁也解释不了的接种史：
 *
 * <table border="1">
 *   <caption>两个方向</caption>
 *   <tr><th>动作</th><th>检查</th><th>为什么</th></tr>
 *   <tr>
 *     <td>标记第 k 剂已接种</td>
 *     <td>{@code dose_no < k} 的行必须全部 {@code done} 或 {@code skipped}</td>
 *     <td>不知道前几剂打没打就记第 k 剂，等于承认"接种史有洞"</td>
 *   </tr>
 *   <tr>
 *     <td>撤销第 k 剂</td>
 *     <td>{@code dose_no > k} 的行不能有 {@code done}</td>
 *     <td>只管前进不管后退，会得到"第 1 剂被撤、第 2/3 剂还绿着"的倒挂</td>
 *   </tr>
 * </table>
 *
 * <p><b>三条不能省的规则：</b>
 * <ol>
 *   <li><b>分组只看 {@code group_key}</b>。同一套方案被加两次是允许的（换牌子继续打、
 *       两地各记一份），按 {@code scheme_id} 分组会让"第 2 组第 1 剂"永远卡在
 *       "第 1 组第 4 剂还没打"上。</li>
 *   <li><b>{@code skipped} 算"已处理"</b>。跳过不是接种，但它表示"这一剂不打了"，
 *       该轮到下一剂了。把它算成"没处理"会让家长永远打不了后面那针。</li>
 *   <li><b>调用方必须传全量同组行（含 skipped）</b>。列表出参可以隐藏不接种项，
 *       这条校验不行——两件事不能共用一个过滤条件。</li>
 * </ol>
 *
 * <p><b>为什么不做成数据库约束</b>：它跨行（看的是同一组的前缀），SQLite 的 {@code CHECK}
 * 只能看当前行；而"多加一个 order 列"意味着每次状态变化都要维护它，必然漂移
 * ——与"逾期不落库"是同一条理由。
 *
 * <p><b>并发边界</b>：这里读的是<b>提交那一刻</b>的同组状态。两个人同时把第 1 剂和第 2 剂
 * 标成已接种，第 2 剂那次可能读到"第 1 剂还是 pending"而被拒——这是可接受的（重试即可）。
 * 要彻底消掉它得把整组串行化，代价不值得。
 */
@Component
public class VaccinationOrderGuard {

    /** 视为"这一剂已经处理过了"的状态：已接种，或明确不打。 */
    private static boolean handled(String status) {
        return "done".equals(status) || "skipped".equals(status);
    }

    /**
     * 前进检查：标记第 {@code doseNo} 剂之前，同组更小的剂次是否都处理过。
     *
     * @param groupRows 同组的<b>全部</b>未删行（含 {@code skipped}），顺序不限
     * @param doseNo    本次要标记的那一剂
     * @return 第一个没处理的剂次；全处理过则 empty。<b>只报第一个</b>——
     *         一次列出三个缺口，用户仍然只能先处理第一个，多列只是噪音
     */
    public Optional<VaccinationRow> firstGap(List<VaccinationRow> groupRows, int doseNo) {
        return groupRows.stream()
                .filter(row -> row.doseNo() < doseNo)
                .filter(row -> !handled(row.status()))
                .min(Comparator.comparingInt(VaccinationRow::doseNo));
    }

    /**
     * 逆向检查：撤销第 {@code doseNo} 剂之前，同组后面是否已经有已接种的剂次。
     *
     * @return 后面最小的那条 {@code done}；没有则 empty。报最小的那条，
     *         因为从后往前撤是用户唯一能走通的路
     */
    public Optional<VaccinationRow> doneAfter(List<VaccinationRow> groupRows, int doseNo) {
        return groupRows.stream()
                .filter(row -> row.doseNo() > doseNo)
                .filter(row -> "done".equals(row.status()))
                .min(Comparator.comparingInt(VaccinationRow::doseNo));
    }

    /**
     * 这一行是否满足"可以标记已接种"：前面的剂次都处理过。
     *
     * <p>列表里的 {@code canRecord} 用它，写接口的校验也用它——<b>同一个判断只有这一处实现</b>，
     * 否则"按钮是亮的、点了报错"或者"按钮灰着、接口其实能过"这两种漂移迟早会出现。
     */
    public boolean prefixClear(List<VaccinationRow> groupRows, int doseNo) {
        return firstGap(groupRows, doseNo).isEmpty();
    }

    /** 这一行是否满足"可以撤销"：同组后面没有已接种的剂次。 */
    public boolean nothingDoneAfter(List<VaccinationRow> groupRows, int doseNo) {
        return doneAfter(groupRows, doseNo).isEmpty();
    }
}
