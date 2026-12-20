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
@Tag(name = "自动补全追番", description = "自动补全追番状态与手动检查")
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
}
