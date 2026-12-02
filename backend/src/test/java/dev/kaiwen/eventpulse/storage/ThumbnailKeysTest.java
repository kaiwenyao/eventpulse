package dev.kaiwen.eventpulse.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * 缩略图 key / URL 规则：两种取址模式（代理 / 直连）都要能从原图地址推导出缩略图地址，
 * 且直连模式的推导结果与 {@link S3MediaStorage#publicUrl(String)} 对缩略图 key 的结果恒等
 * ——否则 EventVo 下发的地址会和对象存储里真实的对象对不上。
 */
class ThumbnailKeysTest {

    @Test
    void thumbKeySwapsTheImageExtension() {
        assertThat(ThumbnailKeys.thumbKey("a.jpg")).isEqualTo("a.thumb.jpg");
        assertThat(ThumbnailKeys.thumbKey("a.jpeg")).isEqualTo("a.thumb.jpg");
        assertThat(ThumbnailKeys.thumbKey("a.JPEG")).isEqualTo("a.thumb.jpg");
        assertThat(ThumbnailKeys.thumbKey("a.png")).isEqualTo("a.thumb.png");
        // WebP 原图解不了码、不会真的生成缩略图，但规则本身对任何已知图片扩展名都有定义。
        assertThat(ThumbnailKeys.thumbKey("a.webp")).isEqualTo("a.thumb.jpg");
        assertThat(ThumbnailKeys.thumbKey("seed/demo-covers/01.jpeg")).isEqualTo("seed/demo-covers/01.thumb.jpg");
        // safeName 允许点号：只动结尾的扩展名。
        assertThat(ThumbnailKeys.thumbKey("uuid-a.b.png")).isEqualTo("uuid-a.b.thumb.png");
        // 没有图片扩展名的 key 直接追加，规则对任意 key 都是全函数。
        assertThat(ThumbnailKeys.thumbKey("cover")).isEqualTo("cover.thumb.jpg");
        assertThatThrownBy(() -> ThumbnailKeys.thumbKey(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void thumbContentTypeFollowsTheThumbExtension() {
        assertThat(ThumbnailKeys.thumbContentType("a.thumb.png")).isEqualTo("image/png");
        assertThat(ThumbnailKeys.thumbContentType("a.thumb.PNG")).isEqualTo("image/png");
        assertThat(ThumbnailKeys.thumbContentType("a.thumb.jpg")).isEqualTo("image/jpeg");
        assertThat(ThumbnailKeys.thumbContentType(null)).isEqualTo("image/jpeg");
    }

    @Test
    void thumbUrlAppendsSegmentToProxyUrls() {
        // 代理回落：public_url 按自增 id 寻址，缩略图走同一路由下的 /thumb。
        assertThat(ThumbnailKeys.thumbUrl("/api/media/images/42")).contains("/api/media/images/42/thumb");
    }

    @Test
    void thumbUrlSwapsTheExtensionOnDirectUrls() {
        assertThat(ThumbnailKeys.thumbUrl("https://s3.kaiwen.dev/eventpulse/seed/demo-covers/01.jpeg"))
                .contains("https://s3.kaiwen.dev/eventpulse/seed/demo-covers/01.thumb.jpg");
        assertThat(ThumbnailKeys.thumbUrl("https://s3.kaiwen.dev/eventpulse/uuid-cover.png"))
                .contains("https://s3.kaiwen.dev/eventpulse/uuid-cover.thumb.png");
    }

    @Test
    void thumbUrlIsEmptyForAddressesWithoutAKnownImageExtension() {
        // 第三方 URL / 带查询串 / 空值：宁可让前端回落原图，也不拼一个大概率 404 的地址。
        assertThat(ThumbnailKeys.thumbUrl("https://cdn.example.com/banner")).isEmpty();
        assertThat(ThumbnailKeys.thumbUrl("https://cdn.example.com/a.jpg?v=2")).isEmpty();
        assertThat(ThumbnailKeys.thumbUrl("/api/media/images/not-an-id")).isEmpty();
        assertThat(ThumbnailKeys.thumbUrl("")).isEmpty();
        assertThat(ThumbnailKeys.thumbUrl(null)).isEmpty();
    }

    @Test
    void directModeDerivationAgreesWithStoragePublicUrl() {
        S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
        S3MediaStorage storage = new S3MediaStorage(s3, "eventpulse", "https://s3.kaiwen.dev/eventpulse/");
        for (String key : List.of("seed/demo-covers/01.jpeg", "uuid-cover.jpg", "uuid-a.b.png", "uuid-x.webp")) {
            String coverUrl = storage.publicUrl(key).orElseThrow();
            Optional<String> derived = ThumbnailKeys.thumbUrl(coverUrl);
            assertThat(derived).as("thumbUrl(%s)", coverUrl).isEqualTo(storage.publicUrl(ThumbnailKeys.thumbKey(key)));
        }
    }
}
