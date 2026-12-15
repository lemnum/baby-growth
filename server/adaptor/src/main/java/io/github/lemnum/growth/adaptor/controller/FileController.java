package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.file.FileService;
import io.github.lemnum.growth.application.file.ImagePurpose;
import java.io.IOException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 图片上传。挂在家庭下，和日记接口同一个前缀——先过家庭鉴权再收字节（07 §3.1）。
 *
 * <p><b>一次一张</b>：小程序的 {@code wx.uploadFile} 本来就一次一个文件。做成批量接口，
 * 第 3 张失败时要么整批重传（用户白等两遍），要么返回部分成功（前端要处理半成功状态），
 * 两种都比"失败就重传这一张"差。
 */
@RestController
@RequestMapping("/api/families/{familyId}/files")
public class FileController {

    private final FileService fileService;

    public FileController(FileService fileService) {
        this.fileService = fileService;
    }

    /**
     * 上传一张图，返回 {@code fileId} 供发日记时引用。
     *
     * <p>part 名固定 {@code file}：小程序 {@code wx.uploadFile} 的 {@code name} 字段与它对齐，
     * 名字对不上会是"参数错误 1000"而不是"没收到文件"，排查时容易走错方向。
     *
     * <p>{@code purpose} 决定审核时机：默认 {@code diary}（上传不审、发布时异步审）；
     * 头像/背景/封面传 {@code profile}，上传时同步审，非 PASS 直接失败且不落盘。
     */
    @PostMapping("/images")
    public ApiResponse<FileService.UploadedImage> upload(@RequestAttribute("currentUserId") long userId,
                                                         @PathVariable long familyId,
                                                         @RequestPart("file") MultipartFile file,
                                                         @RequestParam(name = "purpose",
                                                                 defaultValue = "diary") String purpose) {
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest(1000, "没有收到图片文件");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            throw BizException.badRequest(1000, "图片读取失败，请重试");
        }
        return ApiResponse.ok(fileService.upload(userId, familyId, content, ImagePurpose.parse(purpose)));
    }
}
