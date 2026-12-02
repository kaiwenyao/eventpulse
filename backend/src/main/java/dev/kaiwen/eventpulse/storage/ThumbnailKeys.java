package dev.kaiwen.eventpulse.storage;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 缩略图的 key 与 URL 命名规则——只在这里定义一次。
 *
 * <p>原图的 {@code public_url} 只有两个产生点（{@code MediaService.upload} 与
 * {@code DemoDataSeeder.seedCover}），形状固定：直连模式是 {@code base/key}，
 * 代理模式是 {@code /api/media/images/{id}}。缩略图地址因此可以由原图地址按纯字符串
 * 规则推导，不必为每张封面多查一次 {@code media_assets}：
 * <ul>
 *   <li>代理：{@code /api/media/images/{id}} → {@code /api/media/images/{id}/thumb}
 *       （{@code MediaController} 的路由）</li>
 *   <li>直连：结尾的图片扩展名换成 {@code .thumb.jpg}（PNG 换成 {@code .thumb.png}），
 *       与 {@link MediaStorage#publicUrl(String)} 作用于 {@link #thumbKey(String)} 的结果恒等</li>
 * </ul>
 * 不符合任何规则（第三方 URL、带查询串、null）返回 empty，前端回落显示原图。
 * 前端继续把后端下发的 URL 当不透明字符串，不做任何拼接。
 */
public final class ThumbnailKeys {

    /** 代理模式下图片与缩略图共用的路由前缀（见 {@code MediaController}）。 */
    public static final String PROXY_PREFIX = "/api/media/images/";

    public static final String JPEG_TYPE = "image/jpeg";
    public static final String PNG_TYPE = "image/png";

    private static final String THUMB_SEGMENT = "/thumb";
    private static final String JPEG_THUMB_EXTENSION = ".thumb.jpg";
    private static final String PNG_THUMB_EXTENSION = ".thumb.png";

    private static final Pattern PROXY_URL = Pattern.compile("^" + Pattern.quote(PROXY_PREFIX) + "(\\d+)$");

    /** 组 1 = 去掉扩展名的部分，组 2 = 扩展名（不含点）。 */
    private static final Pattern IMAGE_EXTENSION = Pattern.compile("^(.*)\\.(jpe?g|png|webp)$", Pattern.CASE_INSENSITIVE);

    private ThumbnailKeys() {
    }

    /** 缩略图对象 key：{@code a.jpg → a.thumb.jpg}，{@code a.png → a.thumb.png}；没有图片扩展名时直接追加。 */
    public static String thumbKey(String storageKey) {
        Objects.requireNonNull(storageKey, "storageKey");
        String replaced = replaceExtension(storageKey);
        return replaced == null ? storageKey + JPEG_THUMB_EXTENSION : replaced;
    }

    /** 缩略图对象的 Content-Type，由 key 后缀决定：只有 PNG 原图的缩略图仍是 PNG。 */
    public static String thumbContentType(String thumbKey) {
        return thumbKey != null && thumbKey.toLowerCase(Locale.ROOT).endsWith(PNG_THUMB_EXTENSION)
                ? PNG_TYPE
                : JPEG_TYPE;
    }

    /**
     * 由原图地址推导缩略图地址。返回 empty 表示这张封面没有（或不该有）缩略图地址，
     * 调用方下发的字段为 null，前端回落原图。
     */
    public static Optional<String> thumbUrl(String coverUrl) {
        if (coverUrl == null || coverUrl.isEmpty()) {
            return Optional.empty();
        }
        Matcher proxy = PROXY_URL.matcher(coverUrl);
        if (proxy.matches()) {
            return Optional.of(coverUrl + THUMB_SEGMENT);
        }
        return Optional.ofNullable(replaceExtension(coverUrl));
    }

    /** 把结尾的图片扩展名换成缩略图扩展名；结尾不是已知图片扩展名返回 null。 */
    private static String replaceExtension(String value) {
        Matcher matcher = IMAGE_EXTENSION.matcher(value);
        if (!matcher.matches()) {
            return null;
        }
        String base = matcher.group(1);
        return "png".equalsIgnoreCase(matcher.group(2)) ? base + PNG_THUMB_EXTENSION : base + JPEG_THUMB_EXTENSION;
    }
}
