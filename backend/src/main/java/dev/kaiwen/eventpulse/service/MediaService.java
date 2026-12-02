package dev.kaiwen.eventpulse.service;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.kaiwen.eventpulse.common.BaseContext;
import dev.kaiwen.eventpulse.entity.MediaAsset;
import dev.kaiwen.eventpulse.exception.BusinessException;
import dev.kaiwen.eventpulse.exception.StorageUnavailableException;
import dev.kaiwen.eventpulse.repository.MediaAssetRepository;
import dev.kaiwen.eventpulse.storage.ImageThumbnails;
import dev.kaiwen.eventpulse.storage.MediaStorage;
import dev.kaiwen.eventpulse.storage.StorageException;
import dev.kaiwen.eventpulse.storage.ThumbnailKeys;

@Service
public class MediaService {

    private static final Logger log = LoggerFactory.getLogger(MediaService.class);

    /** {@link MediaAsset#getThumbStatus()} 的两个终态；null 表示尚未生成（worker 回填候选）。 */
    static final String THUMB_READY = "READY";
    static final String THUMB_FAILED = "FAILED";

    private static final Set<String> ALLOWED = Set.of("image/jpeg", "image/png", "image/webp");
    private static final long MAX_BYTES = 2 * 1024 * 1024;

    private final MediaAssetRepository assets;
    private final MediaStorage storage;

    public MediaService(MediaAssetRepository assets, MediaStorage storage) {
        this.assets = assets;
        this.storage = storage;
    }

    @Transactional
    public MediaAsset upload(String filename, String contentType, byte[] bytes) {
        Long ownerId = BaseContext.getUserId();
        if (ownerId == null) {
            throw new BusinessException("Please sign in");
        }
        if (bytes == null || bytes.length == 0) {
            throw new BusinessException("Please choose an image");
        }
        if (bytes.length > MAX_BYTES) {
            throw new BusinessException("Image must be 2MB or smaller");
        }
        String type = contentType == null ? "" : contentType.toLowerCase();
        if (!ALLOWED.contains(type)) {
            throw new BusinessException("Only JPEG, PNG, or WebP is supported");
        }
        String ext = type.endsWith("png") ? "png" : type.endsWith("webp") ? "webp" : "jpg";
        // 对象 key 由后端生成：UUID 保证唯一，用户文件名只作清洗后的可读后缀，
        // 绝不直接用原始文件名当对象路径。
        String key = UUID.randomUUID() + "-" + safeName(filename) + "." + ext;
        try {
            storage.put(key, bytes, type);
        }
        catch (StorageException e) {
            throw new StorageUnavailableException("Image storage is temporarily unavailable", e);
        }
        // 缩略图在落库之前生成：数据库保存失败时补偿删除能把两个对象一起清掉。
        Optional<ImageThumbnails.Thumbnail> thumb = ImageThumbnails.create(bytes, type);
        String thumbKey = ThumbnailKeys.thumbKey(key);
        boolean thumbStored = storeThumbnailQuietly(thumbKey, thumb);
        // 直连地址在 key 生成时就确定，不依赖自增 id；只有代理回落才需要等 id。
        Optional<String> directUrl = storage.publicUrl(key);
        MediaAsset asset = new MediaAsset();
        asset.setOwnerId(ownerId);
        asset.setStorageKey(key);
        asset.setPublicUrl(directUrl.orElse(ThumbnailKeys.PROXY_PREFIX + key));
        asset.setContentType(type);
        asset.setSizeBytes(bytes.length);
        asset.setStatus("ACTIVE");
        try {
            assets.save(asset);
        }
        catch (RuntimeException e) {
            // 数据库保存失败不能指望事务回滚 S3：这里补偿删除刚上传的对象。
            // key 是本次新生成的 UUID，删除不会波及任何已有对象；
            // 补偿也失败时只能留成孤儿对象，打日志人工排查（对象无数据库记录，
            // 不会被读取，也不会被清理任务选中）。
            deleteQuietly(key);
            if (thumbStored) {
                deleteQuietly(thumbKey);
            }
            throw e;
        }
        if (directUrl.isEmpty()) {
            // 代理回落：public_url 非空约束逼着先写 key 拼的占位，
            // 拿到自增 id 后在同一事务里回写成正式地址（脏检查提交 UPDATE）。
            asset.setPublicUrl(ThumbnailKeys.PROXY_PREFIX + asset.getId());
        }
        recordThumbnail(asset, thumbKey, thumb, thumbStored);
        return asset;
    }

    public MediaAsset requireActive(Long id) {
        MediaAsset asset = assets.findById(id).orElseThrow(() -> BusinessException.notFound("Image not found"));
        if (!"ACTIVE".equals(asset.getStatus())) {
            throw BusinessException.notFound("Image not found");
        }
        return asset;
    }

    public byte[] readBytes(MediaAsset asset) {
        try {
            return storage.get(asset.getStorageKey());
        }
        catch (StorageException e) {
            if (e.getKind() == StorageException.Kind.OBJECT_NOT_FOUND) {
                throw BusinessException.notFound("Image file is missing");
            }
            throw new StorageUnavailableException("Image storage is temporarily unavailable", e);
        }
    }

    /**
     * 读缩略图。对象缺失或尚未生成时按需从原图重新生成（代理模式冷启动、对象丢失），
     * 生成结果落存储并回写资产行。原图解不了码（WebP 等）或原图缺失 → 404；存储不可用 → 503。
     */
    public byte[] readThumbBytes(MediaAsset asset) {
        if (THUMB_FAILED.equals(asset.getThumbStatus())) {
            // 已知解不了码（WebP 等）：不再读原图重试，直接 404，前端回落原图。
            throw BusinessException.notFound("Image thumbnail is not available");
        }
        if (asset.getThumbKey() != null) {
            try {
                return storage.get(asset.getThumbKey());
            }
            catch (StorageException e) {
                if (e.getKind() != StorageException.Kind.OBJECT_NOT_FOUND) {
                    throw new StorageUnavailableException("Image storage is temporarily unavailable", e);
                }
                // 对象缺失：落到下面重新生成。
            }
        }
        return ensureThumbnail(asset, readBytes(asset))
                .map(ImageThumbnails.Thumbnail::bytes)
                .orElseThrow(() -> BusinessException.notFound("Image thumbnail is not available"));
    }

    /**
     * 为已有资产生成缩略图并落存储、回写资产行。worker 回填与代理模式懒生成共用。
     * 原图解不了码 → 记 FAILED、返回 empty；缩略图写入失败抛 {@link StorageUnavailableException}，
     * 资产行保持原状等下一轮。
     */
    public Optional<ImageThumbnails.Thumbnail> ensureThumbnail(MediaAsset asset, byte[] original) {
        Optional<ImageThumbnails.Thumbnail> thumb = ImageThumbnails.create(original, asset.getContentType());
        if (thumb.isEmpty()) {
            asset.setThumbStatus(THUMB_FAILED);
            persistThumbnail(asset);
            return Optional.empty();
        }
        String thumbKey = ThumbnailKeys.thumbKey(asset.getStorageKey());
        try {
            storage.put(thumbKey, thumb.get().bytes(), thumb.get().contentType());
        }
        catch (StorageException e) {
            throw new StorageUnavailableException("Image storage is temporarily unavailable", e);
        }
        recordThumbnail(asset, thumbKey, thumb, true);
        if (!persistThumbnail(asset)) {
            // 生成期间资产被软删除：行上没记 thumb_key，清理任务删不到这个对象，这里顺手删掉。
            deleteQuietly(thumbKey);
        }
        return thumb;
    }

    /**
     * 只回写缩略图列（见 {@link MediaAssetRepository#updateThumbnailIfActive}），不碰 status / deleted_at，
     * 避免用生成前读出的旧实体覆盖期间发生的软删除。
     *
     * @return 资产仍在用并已回写时为 true
     */
    private boolean persistThumbnail(MediaAsset asset) {
        int updated = assets.updateThumbnailIfActive(asset.getId(), asset.getThumbKey(), asset.getThumbUrl(),
                asset.getThumbSizeBytes(), asset.getThumbStatus());
        if (updated == 0) {
            log.info("Media asset {} is no longer active; thumbnail result not recorded", asset.getId());
            return false;
        }
        return true;
    }

    /**
     * 软删除：只改数据库状态与审计字段，S3 对象留给 worker 的清理任务在
     * 宽限期后统一删除（见 MediaPurgeWorker），期间可用数据库恢复找回。
     */
    @Transactional
    public void delete(Long id) {
        Long ownerId = BaseContext.getUserId();
        if (ownerId == null) {
            throw new BusinessException("Please sign in");
        }
        MediaAsset asset = assets.findById(id).orElseThrow(() -> BusinessException.notFound("Image not found"));
        if (!ownerId.equals(asset.getOwnerId())) {
            throw BusinessException.forbidden("You can only delete images you uploaded");
        }
        asset.setStatus("DELETED");
        asset.setDeletedAt(java.time.Instant.now());
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        }
        catch (RuntimeException e) {
            log.warn("Failed to clean up uploaded media object {} after database error; it stays orphaned", key, e);
        }
    }

    /** 写缩略图对象。失败只打日志并返回 false：这是瞬时故障，资产行保持「尚未生成」交给 worker 重试。 */
    private boolean storeThumbnailQuietly(String thumbKey, Optional<ImageThumbnails.Thumbnail> thumb) {
        if (thumb.isEmpty()) {
            return false;
        }
        try {
            storage.put(thumbKey, thumb.get().bytes(), thumb.get().contentType());
            return true;
        }
        catch (StorageException e) {
            log.warn("Thumbnail storage temporarily unavailable for {}; left pending for the backfill worker", thumbKey);
            return false;
        }
    }

    /**
     * 把缩略图登记到资产行：解不了码 → FAILED；存储暂时不可用 → 保持 null（待回填）；
     * 否则 READY，缩略图地址与 {@link ThumbnailKeys#thumbUrl(String)} 的推导规则一致。
     */
    private static void recordThumbnail(MediaAsset asset, String thumbKey,
            Optional<ImageThumbnails.Thumbnail> thumb, boolean stored) {
        if (thumb.isEmpty()) {
            asset.setThumbStatus(THUMB_FAILED);
            return;
        }
        if (!stored) {
            return;
        }
        asset.setThumbKey(thumbKey);
        asset.setThumbUrl(ThumbnailKeys.thumbUrl(asset.getPublicUrl()).orElse(null));
        asset.setThumbSizeBytes((long) thumb.get().bytes().length);
        asset.setThumbStatus(THUMB_READY);
    }

    private static String safeName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "cover";
        }
        // Path.getFileName() 对根路径（如 "/"）返回 null，直接 toString() 会 NPE；按空文件名处理。
        java.nio.file.Path fileName = java.nio.file.Path.of(filename).getFileName();
        String base = (fileName == null ? "cover" : fileName.toString()).replaceAll("[^a-zA-Z0-9._-]", "_");
        return base.length() > 40 ? base.substring(0, 40) : base;
    }
}
