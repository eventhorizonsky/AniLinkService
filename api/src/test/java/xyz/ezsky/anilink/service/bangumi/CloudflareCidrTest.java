package xyz.ezsky.anilink.service.bangumi;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cloudflare 网段判定测试。
 *
 * <p>该判定只用于**诊断提示**（识别被污染的 DoH 响应），不参与运行时拦截。
 * 这里用实测到的真实/污染 IP 样本锁定行为。</p>
 */
class CloudflareCidrTest {

    @Test
    void acceptsRealBangumiCloudflareIps() {
        // 实测 doh.pub / DNSPod 返回的 api.bgm.tv 真实地址
        assertTrue(JsonDohDns.isCloudflareIpv4("104.26.8.23"), "104.26.8.23 应为 Cloudflare");
        assertTrue(JsonDohDns.isCloudflareIpv4("104.26.9.23"), "104.26.9.23 应为 Cloudflare");
        assertTrue(JsonDohDns.isCloudflareIpv4("172.67.73.67"), "172.67.73.67 应为 Cloudflare");
    }

    @Test
    void rejectsPoisonedIps() {
        // 实测到的投毒结果：Facebook / Twitter / Verizon 网段
        assertFalse(JsonDohDns.isCloudflareIpv4("69.63.181.12"), "Facebook 网段，应判可疑");
        assertFalse(JsonDohDns.isCloudflareIpv4("108.160.163.117"), "投毒结果，应判可疑");
        assertFalse(JsonDohDns.isCloudflareIpv4("104.244.46.93"), "TWITTER-NETWORK，应判可疑");
        assertFalse(JsonDohDns.isCloudflareIpv4("128.242.240.29"), "Verizon 网段，应判可疑");
        // 注意 104.244.x 与 104.16/104.24 前缀相近，必须能正确区分
        assertTrue(JsonDohDns.isCloudflareIpv4("104.24.1.1"), "104.24/14 属于 Cloudflare");
        assertFalse(JsonDohDns.isCloudflareIpv4("104.244.1.1"), "104.244 不属于 Cloudflare");
    }

    @Test
    void handlesNonIpv4InputGracefully() {
        assertFalse(JsonDohDns.isCloudflareIpv4(null));
        assertFalse(JsonDohDns.isCloudflareIpv4(""));
        assertFalse(JsonDohDns.isCloudflareIpv4("   "));
        // IPv6 不参与可信度评估
        assertFalse(JsonDohDns.isCloudflareIpv4("2a03:2880:f127:83:face:b00c:0:25de"));
        assertFalse(JsonDohDns.isCloudflareIpv4("not-an-ip"));
    }

    @Test
    void boundaryOfPrefixMask() {
        // /13、/14、/16 的边界值
        assertTrue(JsonDohDns.isCloudflareIpv4("104.16.0.0"));
        assertTrue(JsonDohDns.isCloudflareIpv4("104.23.255.255"), "104.16/13 的末尾");
        assertFalse(JsonDohDns.isCloudflareIpv4("104.32.0.0"), "104.16/13 之外");
    }
}
