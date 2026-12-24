package xyz.ezsky.anilink.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;
import xyz.ezsky.anilink.model.vo.ApiResponseVO;
import xyz.ezsky.anilink.service.AutoFillService;

import java.util.Map;

/**
 * 自动补全追番管理接口（仅超级管理员）。
 */
@RestController
@RequestMapping("/api/admin/auto-fill")
@Tag(name = "自动补全追番", description = "自动补全追番状态、候选与日志查看及手动切换")
@SaCheckRole("super-admin")
public class AutoFillController {

    private final AutoFillService autoFillService;

    public AutoFillController(AutoFillService autoFillService) {
        this.autoFillService = autoFillService;
    }

    @GetMapping("/status")
    @Operation(summary = "获取自动补全状态", description = "返回开关、角色层级、各状态目标数量及最近目标/尝试")
    public ApiResponseVO<Map<String, Object>> status() {
        return ApiResponseVO.success(autoFillService.getStatus());
    }

    @PostMapping("/run")
    @Operation(summary = "立即执行一次自动补全检查", description = "异步同步活跃追番并处理到期目标，不阻塞请求")
    public ApiResponseVO<String> run() {
        autoFillService.triggerNowAsync();
        return ApiResponseVO.success("ok", "自动补全检查已触发");
    }

    @GetMapping("/targets/{targetId}")
    @Operation(summary = "获取自动补全目标详情", description = "返回目标信息、最近候选快照、全部尝试记录及最近日志")
    public ApiResponseVO<Map<String, Object>> targetDetail(@PathVariable Long targetId) {
        try {
            return ApiResponseVO.success(autoFillService.getTargetDetail(targetId));
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(404, e.getMessage());
        } catch (Exception e) {
            return ApiResponseVO.fail("获取目标详情失败: " + e.getMessage());
        }
    }

    @PostMapping("/targets/{targetId}/candidates/refresh")
    @Operation(summary = "手动刷新目标候选", description = "重新解析元数据与缺失集并检索候选快照，不启动或取消下载")
    public ApiResponseVO<Map<String, Object>> refreshCandidates(@PathVariable Long targetId) {
        try {
            return ApiResponseVO.success(autoFillService.refreshCandidates(targetId), "候选已刷新");
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        } catch (Exception e) {
            return ApiResponseVO.fail("刷新候选失败: " + e.getMessage());
        }
    }

    @PostMapping("/targets/{targetId}/candidates/{candidateId}/select")
    @Operation(summary = "手动切换候选", description = "取消该目标当前活跃尝试，并立即使用指定候选启动下载")
    public ApiResponseVO<Map<String, Object>> selectCandidate(
            @PathVariable Long targetId,
            @PathVariable Long candidateId) {
        try {
            return ApiResponseVO.success(autoFillService.selectCandidate(targetId, candidateId), "已切换候选并启动下载");
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        } catch (Exception e) {
            return ApiResponseVO.fail("切换候选失败: " + e.getMessage());
        }
    }

    @PostMapping("/targets/{targetId}/ignore")
    @Operation(summary = "忽略该番剧", description = "取消当前活跃尝试，之后不再自动检查新资源")
    public ApiResponseVO<Map<String, Object>> ignoreTarget(@PathVariable Long targetId) {
        try {
            return ApiResponseVO.success(autoFillService.setIgnored(targetId, true), "已忽略该番剧");
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        } catch (Exception e) {
            return ApiResponseVO.fail("忽略番剧失败: " + e.getMessage());
        }
    }

    @PostMapping("/targets/{targetId}/unignore")
    @Operation(summary = "取消忽略该番剧", description = "恢复自动补全检查")
    public ApiResponseVO<Map<String, Object>> unignoreTarget(@PathVariable Long targetId) {
        try {
            return ApiResponseVO.success(autoFillService.setIgnored(targetId, false), "已取消忽略");
        } catch (IllegalArgumentException e) {
            return ApiResponseVO.fail(400, e.getMessage());
        } catch (Exception e) {
            return ApiResponseVO.fail("取消忽略失败: " + e.getMessage());
        }
    }
}
