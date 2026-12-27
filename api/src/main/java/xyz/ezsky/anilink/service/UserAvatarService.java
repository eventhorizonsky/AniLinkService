package xyz.ezsky.anilink.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.model.vo.UserInfoVO;
import xyz.ezsky.anilink.repository.UserRepository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 用户头像设置：Bangumi 绑定头像、QQ 头像直链、本地上传头像。
 */
@Service
@Log4j2
public class UserAvatarService {

    private static final long MAX_UPLOAD_BYTES = 2L * 1024 * 1024;
    private static final Pattern QQ_NUMBER = Pattern.compile("^[1-9]\\d{4,11}$");
    private static final List<String> ALLOWED_EXTENSIONS = List.of("jpg", "png", "webp", "gif");

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private BangumiApiService bangumiApiService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${media.data.root-dir:./data/media-data}")
    private String mediaDataRootDir;

    @Transactional
    public UserInfoVO useBangumiAvatar(Long userId) {
        User user = requireUser(userId);
        if (!StringUtils.hasText(user.getBangumiAccessToken())) {
            throw new IllegalArgumentException("请先绑定 Bangumi 账号");
        }
        ResponseEntity<String> response = bangumiApiService.getMe(user.getBangumiAccessToken());
        if (response.getStatusCode().value() == 401) {
            throw new IllegalArgumentException("Bangumi Token 已过期或无效，请重新绑定");
        }
        if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
            throw new IllegalStateException("Bangumi 服务暂时不可用，请稍后重试");
        }
        try {
            JsonNode profile = objectMapper.readTree(response.getBody());
            JsonNode avatar = profile.path("avatar");
            String avatarUrl = firstText(avatar, "large", "medium", "small");
            if (!StringUtils.hasText(avatarUrl)) {
                throw new IllegalArgumentException("Bangumi 账号没有可用头像");
            }
            user.setAvatarUrl(avatarUrl);
            user.setAvatarSource("bangumi");
            userRepository.save(user);
            return userService.getUserInfoById(userId);
        } catch (IOException e) {
            throw new IllegalStateException("Bangumi 用户信息解析失败");
        }
    }

    @Transactional
    public UserInfoVO useQqAvatar(Long userId, String qqNumber) {
        String normalized = qqNumber == null ? "" : qqNumber.trim();
        if (!QQ_NUMBER.matcher(normalized).matches()) {
            throw new IllegalArgumentException("请输入 5-12 位且不以 0 开头的 QQ 号");
        }
        User user = requireUser(userId);
        user.setQqNumber(normalized);
        user.setAvatarUrl("https://q1.qlogo.cn/g?b=qq&nk=" + normalized + "&s=640");
        user.setAvatarSource("qq");
        userRepository.save(user);
        return userService.getUserInfoById(userId);
    }

    @Transactional
    public UserInfoVO uploadAvatar(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的图片");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("头像图片不能超过 2MB");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new IllegalStateException("读取头像图片失败");
        }
        String extension = detectImageExtension(bytes);
        if (extension == null) {
            throw new IllegalArgumentException("仅支持 JPG、PNG、WebP、GIF 图片");
        }
        User user = requireUser(userId);
        try {
            Path directory = avatarDirectory();
            Files.createDirectories(directory);
            deleteUploadedFiles(userId, directory);
            Path target = directory.resolve(userId + "." + extension);
            Files.write(target, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        } catch (IOException e) {
            log.error("Failed to save avatar for user {}", userId, e);
            throw new IllegalStateException("保存头像文件失败，请检查服务端存储目录");
        }
        user.setAvatarUrl("/api/user/avatar/" + userId + "?v=" + System.currentTimeMillis());
        user.setAvatarSource("upload");
        userRepository.save(user);
        return userService.getUserInfoById(userId);
    }

    @Transactional
    public UserInfoVO resetAvatar(Long userId) {
        User user = requireUser(userId);
        try {
            deleteUploadedFiles(userId, avatarDirectory());
        } catch (IOException e) {
            log.warn("Failed to delete uploaded avatar for user {}: {}", userId, e.getMessage());
        }
        user.setAvatarUrl(null);
        user.setAvatarSource(null);
        userRepository.save(user);
        return userService.getUserInfoById(userId);
    }

    public AvatarFile loadUploadedAvatar(Long userId) {
        if (userId == null) {
            return null;
        }
        Path directory = avatarDirectory();
        for (String extension : ALLOWED_EXTENSIONS) {
            Path file = directory.resolve(userId + "." + extension);
            if (Files.isRegularFile(file)) {
                try {
                    byte[] bytes = Files.readAllBytes(file);
                    return new AvatarFile(bytes, mediaType(extension));
                } catch (IOException e) {
                    log.warn("Failed to read avatar for user {}: {}", userId, e.getMessage());
                    return null;
                }
            }
        }
        return null;
    }

    private User requireUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
    }

    private Path avatarDirectory() {
        return Paths.get(mediaDataRootDir, "avatars");
    }

    private void deleteUploadedFiles(Long userId, Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, userId + ".*")) {
            for (Path old : stream) {
                if (Files.isRegularFile(old)) {
                    Files.deleteIfExists(old);
                }
            }
        }
    }

    private String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = node.path(field).asText(null);
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String detectImageExtension(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return null;
        }
        if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if ((bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
            return "png";
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 12), StandardCharsets.US_ASCII);
        if (head.startsWith("GIF87a") || head.startsWith("GIF89a")) {
            return "gif";
        }
        if (bytes.length >= 12 && head.startsWith("RIFF") && head.substring(8).startsWith("WEBP")) {
            return "webp";
        }
        return null;
    }

    private MediaType mediaType(String extension) {
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "png" -> MediaType.IMAGE_PNG;
            case "gif" -> MediaType.IMAGE_GIF;
            case "webp" -> MediaType.parseMediaType("image/webp");
            default -> MediaType.IMAGE_JPEG;
        };
    }

    public record AvatarFile(byte[] bytes, MediaType mediaType) {
    }
}
