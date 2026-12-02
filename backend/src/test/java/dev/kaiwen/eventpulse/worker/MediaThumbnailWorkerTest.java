package dev.kaiwen.eventpulse.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import dev.kaiwen.eventpulse.common.AppProperties;
import dev.kaiwen.eventpulse.entity.MediaAsset;
import dev.kaiwen.eventpulse.repository.MediaAssetRepository;
import dev.kaiwen.eventpulse.service.MediaService;
import dev.kaiwen.eventpulse.storage.InMemoryMediaStorage;
import dev.kaiwen.eventpulse.storage.TestImages;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 回填任务语义：只取「ACTIVE 且尚未生成缩略图」的记录；解不了码的记 FAILED、不再入选；
 * 存储故障（原图缺失、缩略图写不进去）本轮跳过、状态保持「尚未生成」等重试；
 * 批量大小与排序生效，结果按 ready / failed / skipped 计数。
 */
class MediaThumbnailWorkerTest {

    private InMemoryMediaStorage storage;
    private MediaAssetRepository repo;
    private SimpleMeterRegistry meters;
    private MediaThumbnailWorker worker;

    @BeforeEach
    void setUp() {
        storage = new InMemoryMediaStorage();
        repo = mock(MediaAssetRepository.class);
        AppProperties props = new AppProperties();
        props.getMedia().setThumbnailBatchSize(2);
        when(repo.updateThumbnailIfActive(any(), any(), any(), any(), any())).thenReturn(1);
        meters = new SimpleMeterRegistry();
        worker = new MediaThumbnailWorker(repo, new MediaService(repo, storage), props, meters);
    }

    @AfterEach
    void tearDown() {
        meters.close();
    }

    @Test
    void generatesThumbnailsForPendingAssetsAndMarksUndecodableOnesFailed() throws Exception {
        MediaAsset jpeg = pendingAsset(1L, "a.jpg", "image/jpeg");
        MediaAsset webp = pendingAsset(2L, "b.webp", "image/webp");
        storage.objects.put("a.jpg", TestImages.noise("jpg", 1200, 600));
        storage.objects.put("b.webp", new byte[] {1, 2, 3});
        when(repo.findByStatusAndThumbStatusIsNullAndIdGreaterThan(any(String.class), any(Long.class), any(Pageable.class)))
                .thenReturn(List.of(jpeg, webp));

        worker.backfill();

        assertThat(jpeg.getThumbStatus()).isEqualTo("READY");
        assertThat(jpeg.getThumbKey()).isEqualTo("a.thumb.jpg");
        assertThat(storage.objects).containsKey("a.thumb.jpg");
        // WebP 没有 ImageIO 解码器：终态 FAILED，之后不再被回填任务选中。
        assertThat(webp.getThumbStatus()).isEqualTo("FAILED");
        assertThat(storage.objects).doesNotContainKey("b.thumb.jpg");
        assertThat(count("ready")).isEqualTo(1);
        assertThat(count("failed")).isEqualTo(1);
        assertThat(count("skipped")).isZero();
    }

    @Test
    void storageOutageSkipsTheRoundAndKeepsAssetsPending() throws Exception {
        MediaAsset jpeg = pendingAsset(1L, "a.jpg", "image/jpeg");
        storage.objects.put("a.jpg", TestImages.noise("jpg", 1200, 600));
        storage.failOnPut = true;
        when(repo.findByStatusAndThumbStatusIsNullAndIdGreaterThan(any(String.class), any(Long.class), any(Pageable.class)))
                .thenReturn(List.of(jpeg));

        worker.backfill();

        // 原图读得到但缩略图写不进去：不是终态，资产行原样不动等下一轮。
        assertThat(jpeg.getThumbStatus()).isNull();
        verify(repo, never()).save(any(MediaAsset.class));
        verify(repo, never()).updateThumbnailIfActive(any(), any(), any(), any(), any());
        assertThat(count("skipped")).isEqualTo(1);
    }

    @Test
    void missingOriginalIsSkippedWithoutFailingTheRound() {
        MediaAsset gone = pendingAsset(1L, "gone.jpg", "image/jpeg");
        when(repo.findByStatusAndThumbStatusIsNullAndIdGreaterThan(any(String.class), any(Long.class), any(Pageable.class)))
                .thenReturn(List.of(gone));

        worker.backfill();

        assertThat(gone.getThumbStatus()).isNull();
        assertThat(count("skipped")).isEqualTo(1);
        assertThat(count("ready")).isZero();
        assertThat(count("failed")).isZero();
    }

    @Test
    void queriesActivePendingAssetsWithConfiguredBatchAndIdSort() {
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        when(repo.findByStatusAndThumbStatusIsNullAndIdGreaterThan(status.capture(), any(Long.class), pageable.capture())).thenReturn(List.of());

        worker.backfill();

        assertThat(status.getValue()).isEqualTo("ACTIVE");
        assertThat(pageable.getValue().getPageSize()).isEqualTo(2);
        assertThat(pageable.getValue().getSort()).isEqualTo(Sort.by("id").ascending());
    }

    @Test
    void emptyBatchMakesNoStorageCallsAndRecordsNothing() {
        when(repo.findByStatusAndThumbStatusIsNullAndIdGreaterThan(any(String.class), any(Long.class), any(Pageable.class))).thenReturn(List.of());

        worker.backfill();

        assertThat(storage.objects).isEmpty();
        assertThat(count("ready")).isZero();
        assertThat(count("failed")).isZero();
        assertThat(count("skipped")).isZero();
    }

    @Test
    void cursorMovesPastAFullBatchOfFailuresAndWrapsAtTheEnd() {
        // 批量 2：id 1、2 的原图都缺失（每轮都跳过）。没有游标时每轮都取到这两条，id 3 永远轮不到。
        MediaAsset gone1 = pendingAsset(1L, "gone1.jpg", "image/jpeg");
        MediaAsset gone2 = pendingAsset(2L, "gone2.jpg", "image/jpeg");
        MediaAsset later = pendingAsset(3L, "later.jpg", "image/jpeg");
        when(repo.findByStatusAndThumbStatusIsNullAndIdGreaterThan(eq("ACTIVE"), eq(0L), any(Pageable.class)))
                .thenReturn(List.of(gone1, gone2));
        when(repo.findByStatusAndThumbStatusIsNullAndIdGreaterThan(eq("ACTIVE"), eq(2L), any(Pageable.class)))
                .thenReturn(List.of(later));

        worker.backfill();
        worker.backfill();
        worker.backfill();

        InOrder order = inOrder(repo);
        order.verify(repo).findByStatusAndThumbStatusIsNullAndIdGreaterThan(eq("ACTIVE"), eq(0L), any(Pageable.class));
        order.verify(repo).findByStatusAndThumbStatusIsNullAndIdGreaterThan(eq("ACTIVE"), eq(2L), any(Pageable.class));
        // 第二批不满（扫到末尾）：第三轮回到开头，重试之前跳过的记录。
        order.verify(repo).findByStatusAndThumbStatusIsNullAndIdGreaterThan(eq("ACTIVE"), eq(0L), any(Pageable.class));
        assertThat(count("skipped")).isEqualTo(5);
    }

    private double count(String result) {
        return meters.counter("eventpulse.media.thumbnail", "result", result).count();
    }

    /** seeder 写出来的演示封面就是这个样子：在用、没有缩略图字段。 */
    private static MediaAsset pendingAsset(Long id, String key, String contentType) {
        MediaAsset asset = new MediaAsset();
        asset.setId(id);
        asset.setOwnerId(2L);
        asset.setStorageKey(key);
        asset.setPublicUrl("/api/media/images/" + id);
        asset.setContentType(contentType);
        asset.setSizeBytes(3);
        asset.setStatus("ACTIVE");
        return asset;
    }
}
