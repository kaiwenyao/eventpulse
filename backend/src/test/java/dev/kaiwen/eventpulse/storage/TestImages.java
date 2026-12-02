package dev.kaiwen.eventpulse.storage;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import javax.imageio.ImageIO;

/** 测试用的真实图片字节：带确定性噪点，JPEG 有内容可压，缩略图体积对比才有意义。 */
public final class TestImages {

    private TestImages() {
    }

    /** 大于缩略图长边（800）的噪点图。 */
    public static byte[] noise(String format, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, ((x * 31 + y * 17) & 0xff) << 16 | ((x * 7 + y * 131) & 0xff) << 8 | ((x ^ y) & 0xff));
            }
        }
        return encode(image, format);
    }

    public static byte[] encode(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }
}
