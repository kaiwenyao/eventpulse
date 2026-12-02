package dev.kaiwen.eventpulse.controller;

import java.util.concurrent.TimeUnit;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import dev.kaiwen.eventpulse.common.Result;
import dev.kaiwen.eventpulse.entity.MediaAsset;
import dev.kaiwen.eventpulse.exception.BusinessException;
import dev.kaiwen.eventpulse.exception.StorageUnavailableException;
import dev.kaiwen.eventpulse.service.MediaService;
import dev.kaiwen.eventpulse.storage.ThumbnailKeys;

@RestController
@Profile("api")
@RequestMapping("/api/media/images")
public class MediaController {

    /**
     * 代理模式此前不带任何缓存头，列表页每次刷新都把全部封面重新下载一遍。
     * 同一 id / key 下的内容永不变化（对象不可变，软删除只让地址变 404），
     * 与直连模式下写在 S3 对象上的 Cache-Control 保持一致。
     */
    static final CacheControl IMMUTABLE = CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable();

    private final MediaService media;

    public MediaController(MediaService media) {
        this.media = media;
    }

    @PostMapping
    public Result<MediaAsset> upload(@RequestPart("file") MultipartFile file) {
        try {
            return Result.success(media.upload(file.getOriginalFilename(), file.getContentType(), file.getBytes()));
        }
        catch (BusinessException | StorageUnavailableException e) {
            // 业务校验失败 / 对象存储不可用：保留真实状态码与文案，
            // 不把 503 归并成 400。
            throw e;
        }
        catch (Exception e) {
            throw new BusinessException("Upload failed");
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<byte[]> get(@PathVariable Long id) {
        MediaAsset asset = media.requireActive(id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(asset.getContentType()))
                .cacheControl(IMMUTABLE)
                .body(media.readBytes(asset));
    }

    /**
     * 缩略图（列表页用）。对象缺失或尚未生成时按需生成（见 {@link MediaService#readThumbBytes}）；
     * 已知解不了码的图片 404，前端回落原图。
     */
    @GetMapping("/{id}/thumb")
    public ResponseEntity<byte[]> thumb(@PathVariable Long id) {
        MediaAsset asset = media.requireActive(id);
        byte[] bytes = media.readThumbBytes(asset);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(ThumbnailKeys.thumbContentType(asset.getThumbKey())))
                .cacheControl(IMMUTABLE)
                .body(bytes);
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        media.delete(id);
        return Result.success();
    }
}
