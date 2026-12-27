package xyz.ezsky.anilink.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import xyz.ezsky.anilink.model.dto.MediaIgnoreRuleRequest;
import xyz.ezsky.anilink.model.vo.ApiResponseVO;
import xyz.ezsky.anilink.model.vo.MediaIgnoreRulePreviewVO;
import xyz.ezsky.anilink.model.vo.MediaIgnoreRuleVO;
import xyz.ezsky.anilink.service.MediaIgnoreRuleService;

import java.util.List;

@Tag(name = "媒体忽略规则", description = "持久化的文件/目录/通配符忽略规则管理")
@RestController
@RequestMapping("/api/media-ignore-rules")
public class MediaIgnoreRuleController {

    @Autowired
    private MediaIgnoreRuleService mediaIgnoreRuleService;

    @Operation(summary = "查询忽略规则列表", description = "不传 libraryId 时返回全部规则；传 libraryId 时返回全局规则与该库专属规则")
    @SaCheckRole("super-admin")
    @GetMapping
    public ApiResponseVO<List<MediaIgnoreRuleVO>> listRules(
            @Parameter(description = "媒体库ID，不传则查询全部", required = false)
            @RequestParam(required = false) Long libraryId) {
        return ApiResponseVO.success(mediaIgnoreRuleService.listRules(libraryId));
    }

    @Operation(summary = "创建忽略规则", description = "FILE/DIRECTORY 必须指定媒体库；GLOB 可不指定媒体库作为全局规则")
    @SaCheckRole("super-admin")
    @PostMapping
    public ApiResponseVO<MediaIgnoreRuleVO> createRule(@RequestBody MediaIgnoreRuleRequest request) {
        try {
            return ApiResponseVO.success(mediaIgnoreRuleService.createRule(request), "规则已保存");
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        }
    }

    @Operation(summary = "更新忽略规则", description = "支持修改启用状态、模式与备注，并重算受影响的媒体库")
    @SaCheckRole("super-admin")
    @PutMapping("/{id}")
    public ApiResponseVO<MediaIgnoreRuleVO> updateRule(
            @Parameter(description = "规则ID") @PathVariable Long id,
            @RequestBody MediaIgnoreRuleRequest request) {
        try {
            return ApiResponseVO.success(mediaIgnoreRuleService.updateRule(id, request), "规则已更新");
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        }
    }

    @Operation(summary = "删除忽略规则", description = "删除规则并重算受影响媒体库，不再命中规则的文件会回到待匹配队列")
    @SaCheckRole("super-admin")
    @DeleteMapping("/{id}")
    public ApiResponseVO<Void> deleteRule(
            @Parameter(description = "规则ID") @PathVariable Long id) {
        try {
            mediaIgnoreRuleService.deleteRule(id);
            return ApiResponseVO.success(null, "规则已删除");
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        }
    }

    @Operation(summary = "预览忽略规则命中", description = "只统计已有媒体文件记录，返回命中数量与最多 20 条样例路径，不写库")
    @SaCheckRole("super-admin")
    @PostMapping("/preview")
    public ApiResponseVO<MediaIgnoreRulePreviewVO> previewRule(@RequestBody MediaIgnoreRuleRequest request) {
        try {
            return ApiResponseVO.success(mediaIgnoreRuleService.previewRule(request));
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        }
    }
}
