package dev.kaiwen.eventpulse.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import dev.kaiwen.eventpulse.entity.SeedRun;
import dev.kaiwen.eventpulse.repository.SeedRunRepository;

class SeederServiceTest {

    @Test
    void seedsWithinTransactionAndRecordsTheRun() {
        SeedRunRepository runs = mock(SeedRunRepository.class);
        DemoDataSeeder demo = mock(DemoDataSeeder.class);
        when(runs.existsById("demo-v1")).thenReturn(false);
        SeederService service = new SeederService(runs, demo, mock(DemoDateRefresher.class), "demo-v1", "");

        assertThat(service.seed()).isTrue();
        verify(demo).seed();
        // 完成记录与数据在同一个事务里写入；提交成功才会留下「已完成」。
        verify(runs).save(argThat(run -> "demo-v1".equals(run.getSeedName()) && run.getCompletedAt() != null));
    }

    @Test
    void completedVersionIsSkippedOnJobRetry() {
        SeedRunRepository runs = mock(SeedRunRepository.class);
        DemoDataSeeder demo = mock(DemoDataSeeder.class);
        when(runs.existsById("demo-v1")).thenReturn(true);
        SeederService service = new SeederService(runs, demo, mock(DemoDateRefresher.class), "demo-v1", "");

        assertThat(service.seed()).isFalse();
        verify(demo, never()).seed();
        verify(runs, never()).save(argThat(run -> true));
    }

    @Test
    void failureRollsBackTheCompletionRecord() {
        SeedRunRepository runs = mock(SeedRunRepository.class);
        DemoDataSeeder demo = mock(DemoDataSeeder.class);
        when(runs.existsById("demo-v1")).thenReturn(false);
        doThrow(new IllegalStateException("seed blew up")).when(demo).seed();
        SeederService service = new SeederService(runs, demo, mock(DemoDateRefresher.class), "demo-v1", "");

        assertThatThrownBy(service::seed).isInstanceOf(IllegalStateException.class);
        // 异常路径：save 从未被调用；即便调用了也会随事务回滚，Job 重试可以重新执行。
        verify(runs, times(0)).save(argThat(run -> true));
    }

    @Test
    void refreshKeyShiftsDatesOnceAndMovesTheAnchor() {
        SeedRunRepository runs = mock(SeedRunRepository.class);
        DemoDataSeeder demo = mock(DemoDataSeeder.class);
        DemoDateRefresher refresher = mock(DemoDateRefresher.class);
        Instant seededAt = Instant.parse("2026-09-01T00:00:00Z");
        SeedRun anchor = new SeedRun("demo-v1", seededAt);
        when(runs.existsById("demo-v1")).thenReturn(true);
        when(runs.existsById("refresh:2026-12-02")).thenReturn(false);
        when(runs.findById("demo-v1")).thenReturn(Optional.of(anchor));
        when(refresher.refresh(eq(seededAt), any(Instant.class)))
                .thenReturn(new DemoDateRefresher.Result(true, Duration.ofDays(92), 11, 0, 0, 0, 0, 0, 0));
        SeederService service = new SeederService(runs, demo, refresher, "demo-v1", " 2026-12-02 ");

        assertThat(service.seed()).isTrue();
        verify(demo, never()).seed();
        verify(refresher).refresh(eq(seededAt), any(Instant.class));
        // 锚点前移，下次刷新只平移之后流逝的时间；同时记下这个 key 已经执行过。
        assertThat(anchor.getCompletedAt()).isAfter(seededAt);
        verify(runs).save(anchor);
        verify(runs).save(argThat(run -> "refresh:2026-12-02".equals(run.getSeedName())));
    }

    @Test
    void refreshTooSoonRecordsTheKeyButKeepsTheAnchor() {
        SeedRunRepository runs = mock(SeedRunRepository.class);
        DemoDateRefresher refresher = mock(DemoDateRefresher.class);
        Instant seededAt = Instant.now().minusSeconds(60);
        SeedRun anchor = new SeedRun("demo-v1", seededAt);
        when(runs.existsById("demo-v1")).thenReturn(true);
        when(runs.findById("demo-v1")).thenReturn(Optional.of(anchor));
        when(refresher.refresh(eq(seededAt), any(Instant.class)))
                .thenReturn(DemoDateRefresher.Result.skipped(Duration.ofSeconds(60)));
        SeederService service = new SeederService(runs, mock(DemoDataSeeder.class), refresher, "demo-v1", "k");

        assertThat(service.seed()).isTrue();
        assertThat(anchor.getCompletedAt()).isEqualTo(seededAt);
        verify(runs, never()).save(anchor);
        verify(runs).save(argThat(run -> "refresh:k".equals(run.getSeedName())));
    }

    @Test
    void usedRefreshKeyIsSkipped() {
        SeedRunRepository runs = mock(SeedRunRepository.class);
        DemoDateRefresher refresher = mock(DemoDateRefresher.class);
        when(runs.existsById("demo-v1")).thenReturn(true);
        when(runs.existsById("refresh:2026-12-02")).thenReturn(true);
        SeederService service = new SeederService(runs, mock(DemoDataSeeder.class), refresher, "demo-v1", "2026-12-02");

        assertThat(service.seed()).isFalse();
        verify(refresher, never()).refresh(any(), any());
        verify(runs, never()).save(argThat(run -> true));
    }

    @Test
    void blankRefreshKeyNeverTouchesSeededData() {
        SeedRunRepository runs = mock(SeedRunRepository.class);
        DemoDateRefresher refresher = mock(DemoDateRefresher.class);
        when(runs.existsById("demo-v1")).thenReturn(true);
        SeederService service = new SeederService(runs, mock(DemoDataSeeder.class), refresher, "demo-v1", "  ");

        assertThat(service.seed()).isFalse();
        verify(refresher, never()).refresh(any(), any());
        verify(runs, never()).findById(any());
    }
}
