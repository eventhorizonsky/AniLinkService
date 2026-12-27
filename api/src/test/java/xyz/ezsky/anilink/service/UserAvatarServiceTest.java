package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.model.vo.UserInfoVO;
import xyz.ezsky.anilink.repository.UserRepository;

import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UserAvatarServiceTest {

    @TempDir
    Path tempDir;

    private UserAvatarService service(UserRepository repository, UserService userService) {
        UserAvatarService service = new UserAvatarService();
        ReflectionTestUtils.setField(service, "userRepository", repository);
        ReflectionTestUtils.setField(service, "userService", userService);
        ReflectionTestUtils.setField(service, "mediaDataRootDir", tempDir.toString());
        return service;
    }

    @Test
    void qqAvatarUsesQqImageDirectUrl() {
        UserRepository repository = mock(UserRepository.class);
        UserService userService = mock(UserService.class);
        User user = new User();
        user.setId(1L);
        when(repository.findById(1L)).thenReturn(Optional.of(user));
        when(userService.getUserInfoById(1L)).thenReturn(new UserInfoVO());

        service(repository, userService).useQqAvatar(1L, "123456");

        assertThat(user.getQqNumber()).isEqualTo("123456");
        assertThat(user.getAvatarSource()).isEqualTo("qq");
        assertThat(user.getAvatarUrl()).isEqualTo("https://q1.qlogo.cn/g?b=qq&nk=123456&s=640");
    }

    @Test
    void uploadsRasterImageAndRejectsNonImageContent() {
        UserRepository repository = mock(UserRepository.class);
        UserService userService = mock(UserService.class);
        User user = new User();
        user.setId(2L);
        when(repository.findById(2L)).thenReturn(Optional.of(user));
        when(userService.getUserInfoById(2L)).thenReturn(new UserInfoVO());
        UserAvatarService service = service(repository, userService);

        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
        MockMultipartFile file = new MockMultipartFile("file", "avatar.png", "image/png", png);
        service.uploadAvatar(2L, file);

        assertThat(user.getAvatarSource()).isEqualTo("upload");
        assertThat(user.getAvatarUrl()).startsWith("/api/user/avatar/2?v=");
        assertThat(tempDir.resolve("avatars").resolve("2.png")).exists();

        MockMultipartFile fake = new MockMultipartFile("file", "fake.png", "image/png", "not-an-image".getBytes());
        assertThatThrownBy(() -> service.uploadAvatar(2L, fake))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("仅支持");
    }
}
