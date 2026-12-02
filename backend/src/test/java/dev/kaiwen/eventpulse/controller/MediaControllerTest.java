package dev.kaiwen.eventpulse.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import dev.kaiwen.eventpulse.entity.MediaAsset;
import dev.kaiwen.eventpulse.exception.GlobalExceptionHandler;
import dev.kaiwen.eventpulse.repository.MediaAssetRepository;
import dev.kaiwen.eventpulse.service.MediaService;
import dev.kaiwen.eventpulse.storage.InMemoryMediaStorage;
import dev.kaiwen.eventpulse.storage.TestImages;

/**
 * 图片 GET 端点（走真实 MediaService + 内存存储 + 全局异常处理）：原图与缩略图都带
 * 一年 immutable 缓存头；缩略图缺失时按需生成；已知解不了码 / 已删除 → 404；存储不可用 → 503。
 */
class MediaControllerTest {

    private InMemoryMediaStorage storage;
    private MediaAssetRepository repo;
    private MockMvc mvc;
    private MediaAsset asset;

    @BeforeEach
    void setUp() throws Exception {
        storage = new InMemoryMediaStorage();
        repo = mock(MediaAssetRepository.class);
        mvc = MockMvcBuilders.standaloneSetup(new MediaController(new MediaService(repo, storage)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        asset = new MediaAsset();
        asset.setId(7L);
        asset.setOwnerId(2L);
        asset.setStorageKey("k.jpg");
        asset.setPublicUrl("/api/media/images/7");
        asset.setContentType("image/jpeg");
        asset.setSizeBytes(3);
        asset.setStatus("ACTIVE");
        asset.setThumbKey("k.thumb.jpg");
        asset.setThumbUrl("/api/media/images/7/thumb");
        asset.setThumbSizeBytes(2L);
        asset.setThumbStatus("READY");
        storage.objects.put("k.jpg", new byte[] {9, 8, 7});
        storage.objects.put("k.thumb.jpg", new byte[] {4, 3});
        when(repo.findById(7L)).thenReturn(Optional.of(asset));
        when(repo.updateThumbnailIfActive(any(), any(), any(), any(), any())).thenReturn(1);
    }

    @Test
    void getServesTheOriginalWithImmutableCaching() throws Exception {
        mvc.perform(get("/api/media/images/7"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"))
                .andExpect(header().string("Cache-Control", containsString("max-age=31536000")))
                .andExpect(header().string("Cache-Control", containsString("immutable")))
                .andExpect(content().bytes(new byte[] {9, 8, 7}));
    }

    @Test
    void thumbServesTheStoredThumbnailWithItsContentTypeAndCaching() throws Exception {
        mvc.perform(get("/api/media/images/7/thumb"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"))
                .andExpect(header().string("Cache-Control", containsString("max-age=31536000")))
                .andExpect(header().string("Cache-Control", containsString("immutable")))
                .andExpect(content().bytes(new byte[] {4, 3}));
        // 已有缩略图：不碰数据库。
        verify(repo, never()).save(any());
    }

    @Test
    void thumbContentTypeFollowsTheThumbKeyForPng() throws Exception {
        asset.setStorageKey("k.png");
        asset.setThumbKey("k.thumb.png");
        asset.setContentType("image/png");
        storage.objects.put("k.thumb.png", new byte[] {4, 3});

        mvc.perform(get("/api/media/images/7/thumb"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"));
    }

    @Test
    void thumbIsGeneratedOnDemandWhenMissing() throws Exception {
        // 存量图片：只有原图，没有 thumb_key。
        asset.setThumbKey(null);
        asset.setThumbUrl(null);
        asset.setThumbStatus(null);
        byte[] original = TestImages.noise("jpg", 1200, 600);
        storage.objects.put("k.jpg", original);

        mvc.perform(get("/api/media/images/7/thumb"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"));

        assertThatThumbnailWasGenerated(original);
    }

    @Test
    void thumbIsGeneratedWhenTheThumbnailObjectWasLost() throws Exception {
        byte[] original = TestImages.noise("jpg", 1200, 600);
        storage.objects.put("k.jpg", original);
        storage.objects.remove("k.thumb.jpg");

        mvc.perform(get("/api/media/images/7/thumb"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"));

        assertThatThumbnailWasGenerated(original);
    }

    @Test
    void thumbIsNotFoundForImagesKnownToBeUndecodable() throws Exception {
        asset.setThumbKey(null);
        asset.setThumbUrl(null);
        asset.setThumbStatus("FAILED");
        storage.failOnGet = true; // 任何存储读取都会失败：必须不读原图直接 404。

        mvc.perform(get("/api/media/images/7/thumb")).andExpect(status().isNotFound());
    }

    @Test
    void thumbIsNotFoundWhenNothingCanBeDecoded() throws Exception {
        asset.setThumbKey(null);
        asset.setThumbUrl(null);
        asset.setThumbStatus(null);
        storage.objects.put("k.jpg", new byte[] {1, 2, 3});

        mvc.perform(get("/api/media/images/7/thumb")).andExpect(status().isNotFound());
    }

    @Test
    void deletedAndUnknownAssetsAreNotFound() throws Exception {
        asset.setStatus("DELETED");
        mvc.perform(get("/api/media/images/7")).andExpect(status().isNotFound());
        mvc.perform(get("/api/media/images/7/thumb")).andExpect(status().isNotFound());

        mvc.perform(get("/api/media/images/8/thumb")).andExpect(status().isNotFound());
    }

    @Test
    void storageOutageIsServiceUnavailable() throws Exception {
        storage.failOnGet = true;

        mvc.perform(get("/api/media/images/7")).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/media/images/7/thumb")).andExpect(status().isServiceUnavailable());
    }

    private void assertThatThumbnailWasGenerated(byte[] original) {
        assertThat(asset.getThumbKey()).isEqualTo("k.thumb.jpg");
        assertThat(asset.getThumbStatus()).isEqualTo("READY");
        assertThat(asset.getThumbUrl()).isEqualTo("/api/media/images/7/thumb");
        assertThat(storage.objects.get("k.thumb.jpg")).isNotEmpty().isNotSameAs(original);
        verify(repo).updateThumbnailIfActive(eq(7L), eq("k.thumb.jpg"), eq("/api/media/images/7/thumb"), any(), eq("READY"));
    }
}
