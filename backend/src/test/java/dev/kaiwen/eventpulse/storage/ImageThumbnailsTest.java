package dev.kaiwen.eventpulse.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Optional;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

/**
 * 缩略图生成器的契约：大图缩到长边 800 且保持宽高比；小图原字节复用（不放大、不重编码）；
 * PNG 仍出 PNG 并保留透明；解不了的字节（垃圾数据 / WebP）与超过像素上限的图返回 empty。
 */
class ImageThumbnailsTest {

    @Test
    void shrinksALargeJpegToTheMaxEdgeKeepingTheAspectRatio() throws IOException {
        byte[] original = jpeg(2000, 1000);

        Optional<ImageThumbnails.Thumbnail> result = ImageThumbnails.create(original, "image/jpeg");

        assertThat(result).isPresent();
        assertThat(result.get().contentType()).isEqualTo("image/jpeg");
        BufferedImage thumb = ImageIO.read(new java.io.ByteArrayInputStream(result.get().bytes()));
        assertThat(thumb.getWidth()).isEqualTo(ImageThumbnails.MAX_EDGE);
        assertThat(thumb.getHeight()).isEqualTo(400);
        // 2MB 上限内的封面动辄几 MB，缩略图必须是几十 KB 量级，否则列表页没有变快。
        assertThat((long) result.get().bytes().length).isLessThan(original.length / 4);
    }

    @Test
    void subsampledDecodingHandlesOddDimensions() throws IOException {
        Optional<ImageThumbnails.Thumbnail> result = ImageThumbnails.create(jpeg(1001, 751), "image/jpeg");

        assertThat(result).isPresent();
        BufferedImage thumb = ImageIO.read(new java.io.ByteArrayInputStream(result.get().bytes()));
        assertThat(thumb.getWidth()).isEqualTo(ImageThumbnails.MAX_EDGE);
        assertThat(thumb.getHeight()).isEqualTo(600);
    }

    @Test
    void reusesTheOriginalBytesWhenTheImageAlreadyFits() throws IOException {
        byte[] small = png(400, 300, true);

        Optional<ImageThumbnails.Thumbnail> result = ImageThumbnails.create(small, "image/png");

        // 同一份字节数组：没有重编码，也没有被 size() 放大。
        assertThat(result).isPresent();
        assertThat(result.get().bytes()).isSameAs(small);
        assertThat(result.get().contentType()).isEqualTo("image/png");
    }

    @Test
    void keepsPngOutputAndTransparencyForPngSources() throws IOException {
        Optional<ImageThumbnails.Thumbnail> result = ImageThumbnails.create(png(1200, 600, true), "image/png");

        assertThat(result).isPresent();
        assertThat(result.get().contentType()).isEqualTo("image/png");
        BufferedImage thumb = ImageIO.read(new java.io.ByteArrayInputStream(result.get().bytes()));
        assertThat(thumb.getWidth()).isEqualTo(ImageThumbnails.MAX_EDGE);
        assertThat(thumb.getHeight()).isEqualTo(400);
        // 半透明红（alpha 40）缩放后仍是半透明：没有为了 JPEG 扁平化。
        assertThat(thumb.getColorModel().hasAlpha()).isTrue();
        assertThat((thumb.getRGB(400, 200) >>> 24) & 0xff).isLessThan(255);
    }

    @Test
    void followsTheDeclaredContentTypeForTheOutputFormat() throws IOException {
        // 输出格式跟声明走：thumb key 的扩展名（.thumb.png / .thumb.jpg）就是按声明类型派生的。
        assertThat(ImageThumbnails.create(jpeg(1200, 600), "image/png").orElseThrow().contentType())
                .isEqualTo("image/png");
        assertThat(ImageThumbnails.create(png(1200, 600, false), "image/jpeg").orElseThrow().contentType())
                .isEqualTo("image/jpeg");
        assertThat(ImageThumbnails.create(png(1200, 600, false), null).orElseThrow().contentType())
                .isEqualTo("image/jpeg");
    }

    @Test
    void returnsEmptyForUndecodableBytes() {
        assertThat(ImageThumbnails.create(new byte[] {1, 2, 3}, "image/png")).isEmpty();
        assertThat(ImageThumbnails.create(new byte[0], "image/png")).isEmpty();
        assertThat(ImageThumbnails.create(null, "image/png")).isEmpty();
    }

    @Test
    void returnsEmptyForWebpWhichImageioCannotDecode() {
        // "RIFF" + 长度 + "WEBP" + "VP8 " 块头：JDK 没有 WebP 解码器，按约定不生成缩略图。
        byte[] webp = new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' ', 0, 0, 0, 0};

        assertThat(ImageThumbnails.create(webp, "image/webp")).isEmpty();
    }

    @Test
    void rejectsImagesOverThePixelLimitBeforeDecoding() throws IOException {
        // 60MP：把一张 64×64 JPEG 的 SOF0 尺寸改成 10000×6000，解码器只读头信息就该拒绝。
        byte[] bomb = withJpegDimensions(jpeg(64, 64), 10000, 6000);

        assertThat(ImageThumbnails.create(bomb, "image/jpeg")).isEmpty();
        // 上限本身：48MP 可以，60MP 不行。
        assertThat(ImageThumbnails.withinPixelLimit(8000, 6000)).isTrue();
        assertThat(ImageThumbnails.withinPixelLimit(10000, 6000)).isFalse();
    }

    /** 带确定性噪点的 JPEG：有真实内容可压，体积对比才有意义。 */
    private static byte[] jpeg(int width, int height) throws IOException {
        return TestImages.noise("jpg", width, height);
    }

    private static byte[] png(int width, int height, boolean translucent) throws IOException {
        if (!translucent) {
            return TestImages.noise("png", width, height);
        }
        // 半透明红（alpha 40）：用来验证缩略图没有丢透明通道。
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(255, 0, 0, 40));
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        return TestImages.encode(image, "png");
    }

    /** 按 JPEG 段结构定位 SOF0/SOF2，改写其中的高与宽（不改实际数据，只为骗过头信息）。 */
    private static byte[] withJpegDimensions(byte[] jpeg, int height, int width) {
        byte[] bytes = jpeg.clone();
        int offset = 2;
        while (offset + 4 < bytes.length) {
            assertThat(bytes[offset] & 0xff).as("marker start at %s", offset).isEqualTo(0xff);
            int marker = bytes[offset + 1] & 0xff;
            if (marker == 0xc0 || marker == 0xc2) {
                bytes[offset + 5] = (byte) (height >> 8);
                bytes[offset + 6] = (byte) height;
                bytes[offset + 7] = (byte) (width >> 8);
                bytes[offset + 8] = (byte) width;
                return bytes;
            }
            if (marker == 0xda) {
                break;
            }
            int length = ((bytes[offset + 2] & 0xff) << 8) | (bytes[offset + 3] & 0xff);
            offset += 2 + length;
        }
        throw new IllegalStateException("No SOF marker found in the generated JPEG");
    }
}
