package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.growth.GrowthService;
import io.github.lemnum.growth.application.model.Views.GrowthItem;
import io.github.lemnum.growth.application.model.Views.GrowthPage;
import io.github.lemnum.growth.application.model.Views.GrowthSeries;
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
 * 生长记录：列表、新增、修改、删除、曲线。
 *
 * <p>挂在家庭 + 宝宝两级路径下：{@code familyId} 先做家庭级鉴权（拦掉 ID 遍历），
 * {@code childId} 再做归属反查（{@code 08 §0.4.1}：不信任前端同时传的两个 id）。
 *
 * <p>{@code /series} 是字面量路径，与 {@code /{recordId}} 同时存在时 Spring 优先匹配字面量，
 * 不会把 "series" 当 id 去解析（真解析了也只会得到一个 400）。
 */
@RestController
@RequestMapping("/api/families/{familyId}/children/{childId}/growth")
public class GrowthController {

    private final GrowthService growthService;

    public GrowthController(GrowthService growthService) {
        this.growthService = growthService;
    }

    /**
     * 新增 / 修改的入参。
     *
     * <p>三个测量值都用包装类型 {@code Double}：没量的一项传 {@code null}（缺字段等价）。
     * 用原始 {@code double} 会让"没传"变成 {@code 0}，而 0 厘米是能过类型校验的合法值，
     * 一路写进库里就是一条"这个月没长个子"的记录。
     *
     * <p>{@code measuredOn} 是 {@code 'YYYY-MM-DD'} 字符串，不是毫秒：纯日期语义，
     * 按毫秒存会东八区少一天（与 {@code child.birthday} 同构）。
     */
    public record GrowthRequest(String measuredOn, Double heightCm, Double weightKg, Double headCm) {
    }

    /**
     * 列表：按测量日倒序。
     *
     * <p>{@code page}/{@code pageSize} 缺省即第一页 20 条；{@code pageSize} 上限 100，
     * 超出按 100 算而不是报错——前端改个常量不该换来一个 400。
     */
    @GetMapping
    public ApiResponse<GrowthPage> list(@RequestAttribute("currentUserId") long userId,
                                        @PathVariable long familyId,
                                        @PathVariable long childId,
                                        @RequestParam(required = false) Integer page,
                                        @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(growthService.list(userId, familyId, childId, page, pageSize));
    }

    /** 曲线：{@code metric ∈ height|weight|head}，返回自家点 + 百分位参考线（可能为 null）。 */
    @GetMapping("/series")
    public ApiResponse<GrowthSeries> series(@RequestAttribute("currentUserId") long userId,
                                            @PathVariable long familyId,
                                            @PathVariable long childId,
                                            @RequestParam(required = false) String metric) {
        return ApiResponse.ok(growthService.series(userId, familyId, childId, metric));
    }

    /** 新增。同一天已有记录 → 409/5017，前端据此转去编辑那一天，不要重试。 */
    @PostMapping
    public ApiResponse<GrowthItem> create(@RequestAttribute("currentUserId") long userId,
                                          @PathVariable long familyId,
                                          @PathVariable long childId,
                                          @RequestBody GrowthRequest request) {
        return ApiResponse.ok(growthService.create(userId, familyId, childId,
                request.measuredOn(), request.heightCm(), request.weightKg(), request.headCm()));
    }

    /**
     * 修改：整包替换，漏传的字段等于清空。
     *
     * <p>用 PUT 而不是 PATCH——"传 null 算不算修改"这个问题不该由服务端猜。
     */
    @PutMapping("/{recordId}")
    public ApiResponse<GrowthItem> update(@RequestAttribute("currentUserId") long userId,
                                          @PathVariable long familyId,
                                          @PathVariable long childId,
                                          @PathVariable long recordId,
                                          @RequestBody GrowthRequest request) {
        return ApiResponse.ok(growthService.update(userId, familyId, childId, recordId,
                request.measuredOn(), request.heightCm(), request.weightKg(), request.headCm()));
    }

    /** 删除（软删，无用户侧恢复入口）。重复删 → 404/4006，不做"删了也 200"的伪幂等。 */
    @DeleteMapping("/{recordId}")
    public ApiResponse<Void> delete(@RequestAttribute("currentUserId") long userId,
                                    @PathVariable long familyId,
                                    @PathVariable long childId,
                                    @PathVariable long recordId) {
        growthService.delete(userId, familyId, childId, recordId);
        return ApiResponse.ok();
    }
}
