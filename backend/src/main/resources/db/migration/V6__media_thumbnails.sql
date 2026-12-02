-- 封面缩略图：与原图同一个 media_assets 行，对象走同一套存储与清理。
-- thumb_status 为 NULL 表示尚未生成（存量图片由 worker 回填），READY / FAILED 是终态；
-- FAILED（如 WebP、无法解码）不再重试，前端回落显示原图。
ALTER TABLE media_assets
    ADD COLUMN thumb_key        VARCHAR(300),
    ADD COLUMN thumb_url        VARCHAR(500),
    ADD COLUMN thumb_size_bytes BIGINT,
    ADD COLUMN thumb_status     VARCHAR(20);
