package xyz.ezsky.anilink.service.bangumi;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BangumiEchConfigResolverTest {

    /** 实测 doh.pub 返回的 cloudflare-ech.com HTTPS 记录（468 字节 wire-format）。 */
    private static final String WIRE_RESPONSE_B64 =
            "AACBgAABAAEAAAABDmNsb3VkZmxhcmUtZWNoA2NvbQAAQQABwAwAQQABAAAAIwCIAAEAAAEABgJoMwJoMgAEAAhoEgp2aBILdgAFAEcARf4NAEHMACAAIF2cr2xLe87K06lBdh3PSylPY0LJZi5WTGcQ1KtNszJbAAQAAQABABJjbG91ZGZsYXJlLWVjaC5jb20AAAAGACAmBkcAAAAAAAAAAABoEgp2JgZHAAAAAAAAAAAAaBILdgAAKQIAAAAAAAERAAwBDQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    private static final String JSON_RESPONSE = """
            {"Status":0,"Answer":[{"name":"cloudflare-ech.com.","TTL":37,"type":65,
            "data":"1 . alpn=\\"h3,h2\\" ipv4hint=\\"104.18.10.118,104.18.11.118\\" ech=\\"AEX+DQBBzAAgACBdnK9sS3vOytOpQXYdz0spT2NCyWYuVkxnENSrTbMyWwAEAAEAAQASY2xvdWRmbGFyZS1lY2guY29tAAA=\\""}]}
            """;

    @Test
    void parsesWireFormatHttpsRecord() throws Exception {
        byte[] raw = Base64.getDecoder().decode(WIRE_RESPONSE_B64);
        BangumiEchConfigResolver.Bundle bundle = BangumiEchConfigResolver.parseWireResponse(raw);
        assertNotNull(bundle);
        assertEquals(71, bundle.echConfigList().length);
        assertEquals(List.of("104.18.10.118", "104.18.11.118"), bundle.ipv4Hints());
        // ECHConfigList 以两字节长度开头，71 字节对应 0x0045。
        byte[] list = bundle.echConfigList();
        assertEquals(0x00, list[0] & 0xff);
        assertEquals(0x45, list[1] & 0xff);
    }

    @Test
    void parsesJsonFallbackWithEchAndIpv4Hints() throws Exception {
        BangumiEchConfigResolver.Bundle bundle = BangumiEchConfigResolver.parseJsonResponse(JSON_RESPONSE);
        assertNotNull(bundle);
        assertEquals(71, bundle.echConfigList().length);
        assertEquals(List.of("104.18.10.118", "104.18.11.118"), bundle.ipv4Hints());
    }

    @Test
    void jsonWithoutEchIsRejected() throws Exception {
        assertNull(BangumiEchConfigResolver.parseJsonResponse(
                "{\"Status\":0,\"Answer\":[{\"type\":65,\"data\":\"1 . alpn=\\\"h2\\\"\"}]}"));
    }

    @Test
    void normalizesEndpointShortcuts() {
        List<String> urls = BangumiEchConfigResolver.normalizeEndpoints(
                List.of("doh.pub", "https://dns.alidns.com/resolve", "//doh.pub/dns-query"));
        assertEquals(List.of("https://doh.pub/dns-query", "https://dns.alidns.com/resolve"), urls);
    }

    @Test
    void defaultDohIsNotTheOldPollutedResolver() {
        assertFalse(BangumiEchConfigResolver.DEFAULT_DOH_URL.contains("alidns"));
        assertTrue(BangumiEchConfigResolver.DEFAULT_DOH_FALLBACKS.contains("alidns.com/resolve"));
    }
}
