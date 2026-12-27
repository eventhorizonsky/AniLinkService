package xyz.ezsky.anilink.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import xyz.ezsky.anilink.model.vo.ApiResponseVO;
import xyz.ezsky.anilink.model.vo.UserInfoVO;
import xyz.ezsky.anilink.service.UserAvatarService;

import java.time.Duration;
import java.util.Map;

/**
 * 当前用户头像配置接口。
 */
@RestController
@RequestMapping("/api/user/avatar")
@Tag(name = "用户头像", description = "Bangumi 头像、QQ 头像与自定义上传")
public class UserAvatarController {

    @Autowired
    private UserAvatarService userAvatarService;

    @GetMapping("/{userId}")
    @Operation(summary = "获取上传的头像图片")
    public ResponseEntity<byte[]> getUploadedAvatar(@PathVariable Long userId) {
        UserAvatarService.AvatarFile file = userAvatarService.loadUploadedAvatar(userId);
        if (file == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(file.mediaType())
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
                .body(file.bytes());
    }

    @SaCheckLogin
    @PostMapping("/bangumi")
    @Operation(summary = "使用绑定的 Bangumi 账号头像")
    public ApiResponseVO<UserInfoVO> useBangumiAvatar() {
        UserInfoVO result = userAvatarService.useBangumiAvatar(currentUserId());
        return ApiResponseVO.success(result, "已使用 Bangumi 头像");
    }

    @SaCheckLogin
    @PostMapping("/qq")
    @Operation(summary = "配置 QQ 号并使用 QQ 头像直链")
    public ApiResponseVO<UserInfoVO> useQqAvatar(@RequestBody Map<String, Object> body) {
        Object raw = body == null ? null : body.get("qq");
        UserInfoVO result = userAvatarService.useQqAvatar(currentUserId(), raw == null ? null : String.valueOf(raw));
        return ApiResponseVO.success(result, "已使用 QQ 头像");
    }

    @SaCheckLogin
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "上传自定义头像")
    public ApiResponseVO<UserInfoVO> uploadAvatar(@RequestParam("file") MultipartFile file) {
        UserInfoVO result = userAvatarService.uploadAvatar(currentUserId(), file);
        return ApiResponseVO.success(result, "头像上传成功");
    }

    @SaCheckLogin
    @DeleteMapping
    @Operation(summary = "恢复默认头像")
    public ApiResponseVO<UserInfoVO> resetAvatar() {
        UserInfoVO result = userAvatarService.resetAvatar(currentUserId());
        return ApiResponseVO.success(result, "已恢复默认头像");
    }

    private Long currentUserId() {
        return StpUtil.getLoginIdAsLong();
    }
}
