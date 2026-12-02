package dev.kaiwen.eventpulse.storage;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;
import java.util.Optional;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.coobird.thumbnailator.Thumbnails;

/**
 * 封面缩略图生成器：长边缩到 {@link #MAX_EDGE}，JPEG 质量 {@link #QUALITY}。
 *
 * <p>规格对应发现页卡片的展示尺寸（190px 高、壳层 1240px 宽下的 2× DPR），是产品设计常量，
 * 不做成配置项——卡片尺寸改了才需要改它。
 *
 * <p>「尽力而为」：任何解码/编码失败都返回 empty，由调用方记录 FAILED 并让前端回落原图，
 * 绝不让上传请求失败。解码走 JDK 自带 ImageIO，因此 WebP、CMYK JPEG 这类没有解码器的
 * 格式没有缩略图。
 *
 * <p>内存：先只读头信息拿宽高，超过 {@link #MAX_PIXELS} 的「解压炸弹」直接拒绝；真正解码时按
 * 2 的幂做源子采样（JPEG 解码器原生支持 DCT 缩放），解码缓冲从原图的全尺寸降到略大于目标尺寸，
 * 最后一步再交给 Thumbnailator 做高质量缩小。已经是小图的直接复用原字节——Thumbnailator 的
 * {@code size()} 会放大小图，这里不能让它碰。
 */
public final class ImageThumbnails {

    public static final int MAX_EDGE = 800;
    public static final float QUALITY = 0.8f;

    /** 2MB 的 JPEG 也能编码出上亿像素；50MP（约 200MB ARGB）是 1Gi Pod 能安全承担的上限。 */
    static final long MAX_PIXELS = 50_000_000L;

    private static final Logger log = LoggerFactory.getLogger(ImageThumbnails.class);
    private static final String PNG = "png";
    private static final String JPG = "jpg";

    private ImageThumbnails() {
    }

    /** 缩略图字节 + Content-Type。小图复用原字节时两者都与原图相同。 */
    public record Thumbnail(byte[] bytes, String contentType) {
    }

    /**
     * 由原图字节生成缩略图。
     *
     * @param bytes 原图字节
     * @param contentType 原图声明的 Content-Type（决定输出格式：PNG 出 PNG，其余出 JPEG）
     * @return 缩略图；无法解码、超过像素上限或入参为空时为 empty
     */
    public static Optional<Thumbnail> create(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) {
            return Optional.empty();
        }
        boolean png = contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith(ThumbnailKeys.PNG_TYPE);
        String outputFormat = png ? PNG : JPG;
        String outputType = png ? ThumbnailKeys.PNG_TYPE : ThumbnailKeys.JPEG_TYPE;
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                return Optional.empty();
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                // WebP 等没有 ImageIO 解码器的格式：预期之内，不生成缩略图。
                log.info("No ImageIO decoder for image ({}); thumbnail skipped", contentType);
                return Optional.empty();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (!withinPixelLimit(width, height)) {
                    log.warn("Thumbnail skipped: {}x{} exceeds the {} pixel limit", width, height, MAX_PIXELS);
                    return Optional.empty();
                }
                if (Math.max(width, height) <= MAX_EDGE) {
                    return Optional.of(new Thumbnail(bytes, outputType));
                }
                BufferedImage decoded = decodeSubsampled(reader, width, height);
                // BufferedImage 入参的 Builder 没有 asByteArray()，输出流一样走质量/格式设置。
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Thumbnails.of(decoded)
                        .size(MAX_EDGE, MAX_EDGE)
                        .outputQuality(QUALITY)
                        .outputFormat(outputFormat)
                        .toOutputStream(out);
                return Optional.of(new Thumbnail(out.toByteArray(), outputType));
            }
            finally {
                reader.dispose();
            }
        }
        catch (IOException | RuntimeException e) {
            log.warn("Thumbnail generation failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 像素上限判定，解码前调用；包内可见便于单测。 */
    static boolean withinPixelLimit(int width, int height) {
        return (long) width * height <= MAX_PIXELS;
    }

    /**
     * 按 2 的幂子采样解码：取最大的 n 使「长边 / 2ⁿ」仍不小于目标尺寸，解码结果略大于目标，
     * 交给 Thumbnailator 做最后一步缩小（质量与全尺寸解码后再缩基本一致）。
     */
    private static BufferedImage decodeSubsampled(ImageReader reader, int width, int height) throws IOException {
        int subsample = 1;
        while (Math.max(width, height) / (subsample * 2) >= MAX_EDGE) {
            subsample *= 2;
        }
        ImageReadParam param = reader.getDefaultReadParam();
        param.setSourceSubsampling(subsample, subsample, 0, 0);
        return reader.read(0, param);
    }
}
