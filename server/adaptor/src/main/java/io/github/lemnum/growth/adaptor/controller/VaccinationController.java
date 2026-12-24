package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.model.Views.VaccinationAdded;
import io.github.lemnum.growth.application.model.Views.VaccinationCatalogItem;
import io.github.lemnum.growth.application.model.Views.VaccinationDetail;
import io.github.lemnum.growth.application.model.Views.VaccinationDiseaseDetail;
import io.github.lemnum.growth.application.model.Views.VaccinationRemoved;
import io.github.lemnum.growth.application.model.Views.VaccinationSummary;
import io.github.lemnum.growth.application.model.Views.VaccinationTimeline;
import io.github.lemnum.growth.application.model.Views.VaccinationUpdateResult;
import io.github.lemnum.growth.application.vaccination.VaccinationService;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 疫苗接种：时间轴、概览、疫苗库、详情、添加（目录 / 自定义）、状态机、移除。
 *
 * <p><b>连目录也挂在宝宝路径下</b>（{@code /vaccinations/catalog}），不另开 {@code /api/vaccines}：
 * 疫苗库要标"已添加 2 组"、详情要标"已打到第几剂"，都需要 {@code childId}。
 * 挂到全局路径就得再传一个<b>不被校验</b>的 {@code childId}——那是个越权入口。
 *
 * <p>两级路径各自的用处：{@code familyId} 先做家庭级鉴权（拦掉 ID 遍历），
 * {@code childId} 再做归属反查（{@code 08 §0.4.1}：不信任前端同时传的两个 id）。
 *
 * <p>{@code /summary}、{@code /custom}、{@code /groups/...} 都是字面量段，与
 * {@code /{itemId}} 同时存在时 Spring 优先匹配字面量，不会把 "summary" 当 id 去解析。
 */
@RestController
@RequestMapping("/api/families/{familyId}/children/{childId}/vaccinations")
public class VaccinationController {

    private final VaccinationService vaccinationService;

    public VaccinationController(VaccinationService vaccinationService) {
        this.vaccinationService = vaccinationService;
    }

    /**
     * 添加目录疫苗的入参。
     *
     * <p>{@code confirm} 是"重复添加二次确认"的开关：{@code false} 时若该品种已有组，
     * 服务端返回 {@code 409/5021} + 冲突清单；前端弹窗确认后<b>重发同一个请求</b>并把
     * 它置为 {@code true}，必定成功。不要在前端自己判断"要不要拦"。
     */
    public record AddVaccineRequest(Long vaccineId, Long schemeId, Integer startDoseNo,
                                     Integer doseCount, String plannedOn, Boolean confirm) {
    }

    /**
     * 自定义疫苗计划里的一剂。
     *
     * <p>{@code plannedOn} 可空：不填就是"还没定日子"，那一行不进"下次接种"、也不进逾期统计。
     */
    public record CustomDoseRequest(Integer doseNo, String plannedOn) {
    }

    /**
     * 添加自定义疫苗的入参。
     *
     * <p>新式 {@code doses} 一次提交整组（第 1 剂起连续），同一 {@code groupKey}；
     * 旧式 {@code doseNo} / {@code doseTotal} / {@code plannedOn} 仍兼容（只加一剂、自成一组）。
     * {@code doseTotal} 只在旧式里生效：填了才能显示"第 2/3 剂"，不填只显示"第 2 剂"。
     */
    public record AddCustomRequest(String name, List<CustomDoseRequest> doses,
                                    Integer doseNo, Integer doseTotal,
                                    String plannedOn, Boolean confirm) {
    }

    /**
     * 状态机入参。
     *
     * <p>{@code status} 三态<b>显式传</b>，服务端不猜"传了接种日就自动置 done"——
     * 猜错的代价是把一条计划写成既成事实，而事实是编不回来的。
     *
     * <p>{@code shiftFollowing} 缺省 {@code true}：弹层里"同时顺延后续 N 剂"默认勾选，
     * 用户可关。用包装类型 {@code Boolean} 是为了区分"没传"与"传了 false"。
     */
    public record UpdateRequest(String status, String plannedOn, Boolean shiftFollowing,
                                 String vaccinatedOn, String place, String note, String skipReason) {
    }

    /**
     * 接种表整页。
     *
     * <p>{@code includeSkipped} 缺省 {@code false}：不接种项默认隐藏（家长不想每次都被
     * "这一针不打了"占掉视线）。但 {@code summary} 的计数<b>永远按全量算</b>，
     * 否则打开开关时"已接种 3/27"会跳成"3/25"，用户以为数据变了。
     */
    @GetMapping
    public ApiResponse<VaccinationTimeline> timeline(@RequestAttribute("currentUserId") long userId,
                                                      @PathVariable long familyId,
                                                      @PathVariable long childId,
                                                      @RequestParam(required = false) Boolean includeSkipped) {
        return ApiResponse.ok(vaccinationService.timeline(userId, familyId, childId,
                Boolean.TRUE.equals(includeSkipped)));
    }

    /** 首页入口卡的轻接口：只回概览，不拉全表。 */
    @GetMapping("/summary")
    public ApiResponse<VaccinationSummary> summary(@RequestAttribute("currentUserId") long userId,
                                                    @PathVariable long familyId,
                                                    @PathVariable long childId) {
        return ApiResponse.ok(vaccinationService.summary(userId, familyId, childId));
    }

    /** 疫苗库。{@code category} 缺省 {@code optional}（非免疫规划），{@code keyword} 匹配名称与预防疾病。 */
    @GetMapping("/catalog")
    public ApiResponse<List<VaccinationCatalogItem>> catalog(@RequestAttribute("currentUserId") long userId,
                                                              @PathVariable long familyId,
                                                              @PathVariable long childId,
                                                              @RequestParam(required = false) String category,
                                                              @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(vaccinationService.catalog(userId, familyId, childId, category, keyword));
    }

    /** 疫苗详情：简介 / 注意事项 / 补种原则 / 可预防疾病 / 各方案的剂次，以及宝宝已在计划中的组。 */
    @GetMapping("/catalog/{vaccineId}")
    public ApiResponse<VaccinationDetail> detail(@RequestAttribute("currentUserId") long userId,
                                                  @PathVariable long familyId,
                                                  @PathVariable long childId,
                                                  @PathVariable long vaccineId) {
        return ApiResponse.ok(vaccinationService.detail(userId, familyId, childId, vaccineId));
    }

    /**
     * 疾病介绍：从疫苗详情的「预防疾病」行点进来，返回疾病正文与可预防本病的疫苗列表。
     *
     * <p>与 {@code /catalog/{vaccineId}} 同一套两级鉴权；不存在或已下架返回 {@code 404/4012}。
     */
    @GetMapping("/diseases/{diseaseId}")
    public ApiResponse<VaccinationDiseaseDetail> disease(@RequestAttribute("currentUserId") long userId,
                                                          @PathVariable long familyId,
                                                          @PathVariable long childId,
                                                          @PathVariable long diseaseId) {
        return ApiResponse.ok(vaccinationService.diseaseDetail(userId, familyId, childId, diseaseId));
    }

    /**
     * 添加目录疫苗（从第 {@code startDoseNo} 剂起连续加 {@code doseCount} 剂）。
     *
     * <p>重复添加返回 {@code 409/5021}，带 {@code duplicates[]} + {@code willCreate}——
     * <b>那是提醒，不是拒绝</b>。
     */
    @PostMapping
    public ApiResponse<VaccinationAdded> addVaccine(@RequestAttribute("currentUserId") long userId,
                                                    @PathVariable long familyId,
                                                    @PathVariable long childId,
                                                    @RequestBody AddVaccineRequest request) {
        return ApiResponse.ok(vaccinationService.addVaccine(userId, familyId, childId,
                new VaccinationService.AddVaccineCommand(request.vaccineId(), request.schemeId(),
                        request.startDoseNo(), request.doseCount(), request.plannedOn(),
                        Boolean.TRUE.equals(request.confirm()))));
    }

    /** 添加自定义疫苗：目录里没有的品种，靠名称 + 剂次自描述；新客户端一次提交一组多剂。 */
    @PostMapping("/custom")
    public ApiResponse<VaccinationAdded> addCustom(@RequestAttribute("currentUserId") long userId,
                                                   @PathVariable long familyId,
                                                   @PathVariable long childId,
                                                   @RequestBody AddCustomRequest request) {
        List<VaccinationService.CustomDose> doses = request.doses() == null
                ? null
                : request.doses().stream()
                        .map(dose -> dose == null ? null
                                : new VaccinationService.CustomDose(dose.doseNo(), dose.plannedOn()))
                        .toList();
        return ApiResponse.ok(vaccinationService.addCustom(userId, familyId, childId,
                new VaccinationService.AddCustomCommand(request.name(), doses,
                        request.doseNo(), request.doseTotal(), request.plannedOn(),
                        Boolean.TRUE.equals(request.confirm()))));
    }

    /** 记录 / 修改 / 撤销 / 平移 / 跳过 / 取消跳过，全走这一个状态机。 */
    @PutMapping("/{itemId}")
    public ApiResponse<VaccinationUpdateResult> update(@RequestAttribute("currentUserId") long userId,
                                                        @PathVariable long familyId,
                                                        @PathVariable long childId,
                                                        @PathVariable long itemId,
                                                        @RequestBody UpdateRequest request) {
        return ApiResponse.ok(vaccinationService.update(userId, familyId, childId, itemId,
                new VaccinationService.UpdateCommand(request.status(), request.plannedOn(),
                        request.shiftFollowing() == null || request.shiftFollowing(),
                        request.vaccinatedOn(), request.place(), request.note(),
                        request.skipReason())));
    }

    /** 单条移除。{@code auto} 单条不可移除（会留下"免疫规划缺一剂"的空洞），整组可以。 */
    @DeleteMapping("/{itemId}")
    public ApiResponse<VaccinationRemoved> removeItem(@RequestAttribute("currentUserId") long userId,
                                                      @PathVariable long familyId,
                                                      @PathVariable long childId,
                                                      @PathVariable long itemId) {
        return ApiResponse.ok(vaccinationService.removeItem(userId, familyId, childId, itemId));
    }

    /** 整组移除。组内有已接种的剂次 → {@code 400/1059}，要先撤销再删。 */
    @DeleteMapping("/groups/{groupKey}")
    public ApiResponse<VaccinationRemoved> removeGroup(@RequestAttribute("currentUserId") long userId,
                                                       @PathVariable long familyId,
                                                       @PathVariable long childId,
                                                       @PathVariable String groupKey) {
        return ApiResponse.ok(vaccinationService.removeGroup(userId, familyId, childId, groupKey));
    }
}
