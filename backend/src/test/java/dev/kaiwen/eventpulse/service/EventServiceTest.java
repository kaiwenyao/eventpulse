package dev.kaiwen.eventpulse.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import dev.kaiwen.eventpulse.entity.Event;
import dev.kaiwen.eventpulse.repository.EventRepository;

/**
 * EventVo.coverThumbUrl 与 coverUrl 一并由后端下发：前端不拼 URL，只认这两个不透明字符串。
 */
class EventServiceTest {

    private final EventService service = new EventService(mock(EventRepository.class));

    @Test
    void coverThumbUrlIsDerivedFromTheCoverUrl() {
        // 代理模式（本地磁盘 / 未配公开基址）
        assertThat(service.toVo(event("/api/media/images/42")).coverThumbUrl())
                .isEqualTo("/api/media/images/42/thumb");
        // 直连模式
        assertThat(service.toVo(event("https://s3.kaiwen.dev/eventpulse/seed/demo-covers/01.jpeg")).coverThumbUrl())
                .isEqualTo("https://s3.kaiwen.dev/eventpulse/seed/demo-covers/01.thumb.jpg");
    }

    @Test
    void coverThumbUrlIsNullWhenThereIsNoUsableCover() {
        assertThat(service.toVo(event(null)).coverThumbUrl()).isNull();
        // 第三方地址：没有缩略图可推导，前端回落原图本身。
        assertThat(service.toVo(event("https://cdn.example.com/banner")).coverThumbUrl()).isNull();
    }

    private static Event event(String coverUrl) {
        Event event = new Event();
        event.setId(1L);
        event.setTitle("Indie Rock Night");
        event.setDescription("d");
        event.setCategory("music");
        event.setCity("Berlin");
        Instant starts = Instant.now().plusSeconds(14L * 24 * 3600);
        event.setStartsAt(starts);
        event.setEndsAt(starts.plusSeconds(3 * 3600));
        event.setPriceCents(100);
        event.setCapacity(10);
        event.setSold(0);
        event.setMaxQuantityPerBooking(10);
        event.setOrganiserId(2L);
        event.setStatus("PUBLISHED");
        event.setCoverUrl(coverUrl);
        return event;
    }
}
