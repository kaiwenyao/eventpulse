package dev.kaiwen.eventpulse.storage;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 测试用内存 MediaStorage：记录 put/delete 结果，可按操作注入「存储不可用」
 * 失败，让业务/清理逻辑不依赖任何真实 IO。
 */
public class InMemoryMediaStorage implements MediaStorage {

    public final Map<String, byte[]> objects = new HashMap<>();
    public final Map<String, String> contentTypes = new HashMap<>();

    /** 非 null 时 publicUrl 返回 base + "/" + key，模拟已配公开基址的 S3。 */
    public String publicBaseUrl;

    public boolean failOnPut;
    public boolean failOnGet;
    public boolean failOnDelete;
    /** 只对缩略图对象（key 含 .thumb.）注入写入失败，其余照常成功（模拟原图写成功、缩略图写失败）。 */
    public boolean failThumbPuts;
    /** 只对这些 key 注入删除失败，其余照常成功（模拟部分对象删除失败）。 */
    public final java.util.Set<String> failDeleteKeys = new java.util.HashSet<>();

    @Override
    public Optional<String> publicUrl(String key) {
        return publicBaseUrl == null ? Optional.empty() : Optional.of(publicBaseUrl + "/" + key);
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        if (failOnPut || (failThumbPuts && key.contains(".thumb."))) {
            throw StorageException.unavailable("injected put failure", null);
        }
        objects.put(key, bytes);
        contentTypes.put(key, contentType);
    }

    @Override
    public byte[] get(String key) {
        if (failOnGet) {
            throw StorageException.unavailable("injected get failure", null);
        }
        byte[] bytes = objects.get(key);
        if (bytes == null) {
            throw StorageException.objectNotFound(key, null);
        }
        return bytes;
    }

    @Override
    public void delete(String key) {
        if (failOnDelete || failDeleteKeys.contains(key)) {
            throw StorageException.unavailable("injected delete failure", null);
        }
        objects.remove(key);
        contentTypes.remove(key);
    }
}