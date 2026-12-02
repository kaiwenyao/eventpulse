package dev.kaiwen.eventpulse.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "media_assets")
public class MediaAsset {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Column(name = "storage_key", nullable = false)
    private String storageKey;

    @Column(name = "public_url", nullable = false)
    private String publicUrl;

    @Column(name = "content_type", nullable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(nullable = false)
    private String status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** 缩略图对象 key（由 storage_key 按规则派生，见 ThumbnailKeys）；尚未生成或生成失败时为 null。 */
    @Column(name = "thumb_key", length = 300)
    private String thumbKey;

    @Column(name = "thumb_url", length = 500)
    private String thumbUrl;

    /** 用包装类型：列可空，原始类型会把「尚未生成」写成 0 字节。 */
    @Column(name = "thumb_size_bytes")
    private Long thumbSizeBytes;

    /** null = 尚未生成（worker 回填候选）；READY / FAILED 为终态。 */
    @Column(name = "thumb_status", length = 20)
    private String thumbStatus;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public void setStorageKey(String storageKey) {
        this.storageKey = storageKey;
    }

    public String getPublicUrl() {
        return publicUrl;
    }

    public void setPublicUrl(String publicUrl) {
        this.publicUrl = publicUrl;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public void setSizeBytes(long sizeBytes) {
        this.sizeBytes = sizeBytes;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public void setDeletedAt(Instant deletedAt) {
        this.deletedAt = deletedAt;
    }

    public String getThumbKey() {
        return thumbKey;
    }

    public void setThumbKey(String thumbKey) {
        this.thumbKey = thumbKey;
    }

    public String getThumbUrl() {
        return thumbUrl;
    }

    public void setThumbUrl(String thumbUrl) {
        this.thumbUrl = thumbUrl;
    }

    public Long getThumbSizeBytes() {
        return thumbSizeBytes;
    }

    public void setThumbSizeBytes(Long thumbSizeBytes) {
        this.thumbSizeBytes = thumbSizeBytes;
    }

    public String getThumbStatus() {
        return thumbStatus;
    }

    public void setThumbStatus(String thumbStatus) {
        this.thumbStatus = thumbStatus;
    }
}
