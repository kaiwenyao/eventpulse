package dev.kaiwen.eventpulse.worker;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.kaiwen.eventpulse.common.AppProperties;
import dev.kaiwen.eventpulse.entity.MediaAsset;
import dev.kaiwen.eventpulse.repository.MediaAssetRepository;
import dev.kaiwen.eventpulse.service.MediaService;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * 存量图片的缩略图回填（仅 worker Profile）。
 *
 * <p>新上传的图片在 {@code MediaService.upload} 里就地生成缩略图；这里补齐两类存量：
 * seeder 只写了数据库行的演示封面，以及缩略图功能上线前就已存在的上传图片。
 * 取 {@code status=ACTIVE} 且 {@code thumb_status} 为空的记录逐个生成：
 * 解不了码的由 MediaService 记 FAILED（之后不再入选）；存储不可用等瞬时故障本轮跳过、
 * 状态保持「尚未生成」等下一轮。启动后很快跑第一轮，新部署的演示封面一分钟内就有缩略图。
 *
 * <p>多个 Worker 同时跑到同一张图无害：对象 key 由原图 key 确定，重复写入的是等价内容，
 * 资产行也只是写成相同的值。直连模式下浏览器直接取对象存储，回填完成前列表页会回落原图。
 */
@Component
@Profile("worker")
@ConditionalOnProperty(prefix = "eventpulse.media", name = "thumbnail-enabled", havingValue = "true", matchIfMissing = true)
public class MediaThumbnailWorker {

    private static final Logger log = LoggerFactory.getLogger(MediaThumbnailWorker.class);

    private final MediaAssetRepository assets;
    private final MediaService media;
    private final AppProperties properties;
    private final MeterRegistry meters;

    /**
     * 上一批的最大 id。若每轮都只取 id 升序的第一页，反复失败（原图缺失等）的低 id 记录攒满一批后
     * 每轮都取到同一批，更大 id 的记录永远轮不到；游标让每轮接着上一轮往后扫，扫到末尾再回到 0。
     * 只存在本实例内存里，重启后从头扫即可；@Scheduled 默认单线程执行，不需要同步。
     */
    private long cursor = 0L;

    public MediaThumbnailWorker(MediaAssetRepository assets, MediaService media,
            AppProperties properties, MeterRegistry meters) {
        this.assets = assets;
        this.media = media;
        this.properties = properties;
        this.meters = meters;
    }

    @Scheduled(
            fixedDelayString = "${eventpulse.media.thumbnail-fixed-delay-ms:3600000}",
            initialDelayString = "${eventpulse.media.thumbnail-initial-delay-ms:30000}")
    public void backfill() {
        int batchSize = properties.getMedia().getThumbnailBatchSize();
        List<MediaAsset> batch = assets.findByStatusAndThumbStatusIsNullAndIdGreaterThan("ACTIVE", cursor,
                PageRequest.of(0, batchSize, Sort.by("id").ascending()));
        // 不满一批说明已扫到末尾：下一轮从头再来，重试之前跳过的记录；否则下一轮从本批末尾继续。
        cursor = batch.size() < batchSize ? 0L : batch.get(batch.size() - 1).getId();
        if (batch.isEmpty()) {
            return;
        }
        int ready = 0;
        int failed = 0;
        int skipped = 0;
        for (MediaAsset asset : batch) {
            try {
                if (media.ensureThumbnail(asset, media.readBytes(asset)).isPresent()) {
                    ready++;
                }
                else {
                    failed++;
                }
            }
            catch (RuntimeException e) {
                // 存储不可用 / 原图读取失败：本轮跳过，保持「尚未生成」等下一轮重试。
                skipped++;
                log.warn("Skip thumbnailing media object {} this round: {}", asset.getStorageKey(), e.getMessage());
            }
        }
        meters.counter("eventpulse.media.thumbnail", "result", "ready").increment(ready);
        meters.counter("eventpulse.media.thumbnail", "result", "failed").increment(failed);
        meters.counter("eventpulse.media.thumbnail", "result", "skipped").increment(skipped);
        log.info("Media thumbnail round: {} ready, {} failed, {} skipped", ready, failed, skipped);
    }
}
