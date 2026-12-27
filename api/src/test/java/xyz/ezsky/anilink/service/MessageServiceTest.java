package xyz.ezsky.anilink.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import xyz.ezsky.anilink.model.entity.Message;
import xyz.ezsky.anilink.model.vo.MessageVO;
import xyz.ezsky.anilink.repository.MessageRepository;
import xyz.ezsky.anilink.service.notification.NotificationSenderManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MessageServiceTest {

    @Test
    void skipsDuplicateEpisodeUpdateForSameUserAndEpisode() {
        MessageRepository repository = mock(MessageRepository.class);
        NotificationSenderManager senderManager = mock(NotificationSenderManager.class);
        MessageService service = new MessageService();
        ReflectionTestUtils.setField(service, "messageRepository", repository);
        ReflectionTestUtils.setField(service, "notificationSenderManager", senderManager);

        when(repository.existsByUserIdAndTypeAndAnimeIdAndEpisodeId(7L, "episode_update", 100L, "ep-1"))
                .thenReturn(true);

        MessageVO result = service.createEpisodeUpdateMessageIfAbsent(
                7L, "新剧集更新", "内容", 100L, "测试番剧", 55L, "ep-1");

        assertThat(result).isNull();
        verify(repository, never()).save(any());
        verify(senderManager, never()).sendNotification(any(), any());
    }

    @Test
    void createsMessageWhenEpisodeHasNotBeenNotified() {
        MessageRepository repository = mock(MessageRepository.class);
        NotificationSenderManager senderManager = mock(NotificationSenderManager.class);
        MessageService service = new MessageService();
        ReflectionTestUtils.setField(service, "messageRepository", repository);
        ReflectionTestUtils.setField(service, "notificationSenderManager", senderManager);

        when(repository.existsByUserIdAndTypeAndAnimeIdAndEpisodeId(7L, "episode_update", 100L, "ep-2"))
                .thenReturn(false);
        when(repository.save(any(Message.class))).thenAnswer(inv -> {
            Message message = inv.getArgument(0);
            message.setId(99L);
            return message;
        });

        MessageVO result = service.createEpisodeUpdateMessageIfAbsent(
                7L, "新剧集更新", "内容", 100L, "测试番剧", 56L, "ep-2");

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(99L);
        verify(repository).save(any(Message.class));
        verify(senderManager).sendNotification(any(), any());
    }
}
