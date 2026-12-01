package com.babygrowth.adaptor.controller;

import com.babygrowth.adaptor.web.ApiResponse;
import com.babygrowth.application.family.FamilyService;
import com.babygrowth.application.model.Views.MyFamiliesView;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 家庭与宝宝档案：我的家庭列表、创建家庭、添加宝宝档案。 */
@RestController
@RequestMapping("/api/families")
public class FamilyController {

    private final FamilyService familyService;

    public FamilyController(FamilyService familyService) {
        this.familyService = familyService;
    }

    public record CreateFamilyRequest(String name) {
    }

    public record AddChildRequest(String name, String gender, String birthday) {
    }

    /**
     * 我的家庭列表（含每家的宝宝与配额）。
     *
     * <p>前端启动时唯一必须调的家庭接口：小程序重启后没有任何本地状态能推出 familyId，
     * 没有它就无法进入时间轴。返回整包而不是分页——一个用户的家庭数是个位数。
     */
    @GetMapping
    public ApiResponse<MyFamiliesView> list(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(familyService.listMyFamilies(userId));
    }

    @PostMapping
    public ApiResponse<Map<String, Long>> create(@RequestAttribute("currentUserId") long userId,
                                                 @RequestBody CreateFamilyRequest request) {
        long familyId = familyService.createFamily(userId, request.name());
        return ApiResponse.ok(Map.of("familyId", familyId));
    }

    @PostMapping("/{familyId}/children")
    public ApiResponse<Map<String, Long>> addChild(@RequestAttribute("currentUserId") long userId,
                                                   @PathVariable long familyId,
                                                   @RequestBody AddChildRequest request) {
        long childId = familyService.addChild(userId, familyId, request.name(),
                request.gender(), request.birthday());
        return ApiResponse.ok(Map.of("childId", childId));
    }
}
