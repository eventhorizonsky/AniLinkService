package xyz.ezsky.anilink.service.bangumi;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实网络下的 ECH 端到端验证（默认跳过）。
 *
 * <p>运行前先构建 {@code ech-helper}，再设置
 * {@code ANILINK_ECH_LIVE_TEST=1}。该测试会真实访问 api.bgm.tv / lain.bgm.tv，
 * 用于验证 TLS 1.3 ECH 被 Cloudflare 接受，而不是只验证 DoH 能解析。</p>
 */
@EnabledIfEnvironmentVariable(named = "ANILINK_ECH_LIVE_TEST", matches = "1")
class BangumiEchLiveTest {

    @Test
    void echHandshakeAcceptedAndApiReachable() throws Exception {
        BangumiEchConfigResolver resolver = new BangumiEchConfigResolver();
        BangumiEchTransport transport = new BangumiEchTransport();
        Field field = BangumiEchTransport.class.getDeclaredField("configResolver");
        field.setAccessible(true);
        field.set(transport, resolver);

        List<String> doh = List.of(
                BangumiEchConfigResolver.DEFAULT_DOH_URL,
                BangumiEchConfigResolver.DEFAULT_DOH_FALLBACKS);
        BangumiEchConfigResolver.Bundle bundle = transport.resolveConfig(doh);
        assertTrue(bundle.echConfigList().length > 10);
        assertTrue(!bundle.ipv4Hints().isEmpty());

        OkHttpClient client = new EchOkHttpClient(transport, doh, 25_000L, true);
        Request request = new Request.Builder()
                .url("https://api.bgm.tv/v0/subjects/2")
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .header("Accept", "application/json")
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            String body = response.body() == null ? "" : response.body().string();
            assertEquals(200, response.code(), body);
            assertEquals(BangumiEchTransport.ECH_ACCEPTED, response.header("X-AniLink-ECH"));
            assertTrue(body.contains("\"id\":2"), body);
        }
    }

    @Test
    void echImageRequestWorks() throws Exception {
        BangumiEchConfigResolver resolver = new BangumiEchConfigResolver();
        BangumiEchTransport transport = new BangumiEchTransport();
        Field field = BangumiEchTransport.class.getDeclaredField("configResolver");
        field.setAccessible(true);
        field.set(transport, resolver);

        List<String> doh = List.of(BangumiEchConfigResolver.DEFAULT_DOH_URL);
        OkHttpClient client = new EchOkHttpClient(transport, doh, 25_000L, true);
        Request request = new Request.Builder()
                .url("https://lain.bgm.tv/img/no_icon_subject.png")
                .header("User-Agent", BangumiHttpClientProvider.userAgent())
                .header("Range", "bytes=0-1023")
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            assertTrue(response.code() == 200 || response.code() == 206, "HTTP " + response.code());
            assertEquals(BangumiEchTransport.ECH_ACCEPTED, response.header("X-AniLink-ECH"));
            assertTrue(response.header("Content-Type", "").startsWith("image/"));
        }
    }

    @Test
    void echConfigCanComeFromAliDnsJsonFallback() throws Exception {
        BangumiEchConfigResolver resolver = new BangumiEchConfigResolver();
        BangumiEchConfigResolver.Bundle bundle = resolver.resolve(
                List.of(BangumiEchConfigResolver.DEFAULT_DOH_FALLBACKS));
        assertTrue(bundle.echConfigList().length > 10);
        assertEquals(List.of("104.18.10.118", "104.18.11.118"), bundle.ipv4Hints());
        assertTrue(bundle.dohEndpoint().contains("alidns.com/resolve"));
    }
}
