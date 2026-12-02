package dev.kaiwen.eventpulse.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import dev.kaiwen.eventpulse.entity.MediaAsset;

public interface MediaAssetRepository extends JpaRepository<MediaAsset, Long> {

    Optional<MediaAsset> findByIdAndOwnerId(Long id, Long ownerId);

    /** 软删除宽限期已过的资产，按 id 升序分批取，供 worker 清理 S3 对象。 */
    List<MediaAsset> findByStatusAndDeletedAtBefore(String status, Instant deletedAt, Pageable pageable);

    /**
     * 仍未生成缩略图的在用资产（thumb_status 为空）中 id 大于游标的，按 id 升序分批取，供 worker 回填。
     * 游标让每轮接着上一轮往后扫，反复失败的低 id 记录不会占满每一批。
     */
    List<MediaAsset> findByStatusAndThumbStatusIsNullAndIdGreaterThan(String status, Long id, Pageable pageable);

    /**
     * 只回写缩略图列，且仅当资产仍是 ACTIVE。不用 save(entity)：调用方手里的实体是生成缩略图之前
     * 读出来的，整行 merge 会把期间发生的软删除（status / deleted_at）覆盖回去。
     *
     * @return 受影响行数；0 表示资产已不在用（期间被删除）
     */
    @Transactional
    @Modifying
    @Query("update MediaAsset a"
            + " set a.thumbKey = :thumbKey, a.thumbUrl = :thumbUrl,"
            + " a.thumbSizeBytes = :thumbSizeBytes, a.thumbStatus = :thumbStatus"
            + " where a.id = :id and a.status = 'ACTIVE'")
    int updateThumbnailIfActive(@Param("id") Long id, @Param("thumbKey") String thumbKey,
            @Param("thumbUrl") String thumbUrl, @Param("thumbSizeBytes") Long thumbSizeBytes,
            @Param("thumbStatus") String thumbStatus);
}
