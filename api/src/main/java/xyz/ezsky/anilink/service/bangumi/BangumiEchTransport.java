package xyz.ezsky.anilink.service.bangumi;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 真正的 ECH 出口。
 *
 * <p>Java 17/21 的标准 TLS 与 OkHttp 都不支持 ECH（Encrypted Client Hello），
 * 因此这里调用仓库内 {@code ech-helper}（Rust + Rustls）完成 TLS 1.3 + ECH 握手。
 * 该助手只接受一个内层目标域名、若干 Cloudflare 边缘 IP 与 ECHConfigList，
 * 从 stdin 读取原始 HTTP/1.1 请求，向 stdout 写回原始响应；ECH 未被接受时直接失败，
 * 绝不回退到明文 SNI。</p>
 */
@Component
@Log4j2
public class BangumiEchTransport {

    /** 助手输出的 ECH 接受标记。 */
    public static final String ECH_ACCEPTED = "Accepted";

    private static final int MAX_RESPONSE_BYTES = 32 * 1024 * 1024;
    private static final List<String> FALLBACK_EDGE_IPS = List.of(
            "104.18.10.118",
            "104.18.11.118",
            "104.16.248.249",
            "104.16.249.249"
    );

    @Autowired
    private BangumiEchConfigResolver configResolver;

    @Value("${bangumi.ech.helper-path:${ECH_HELPER_PATH:}}")
    private String configuredHelperPath;

    private volatile String resolvedHelperPath;

    /** 读取当前配置对应的 ECH 配置包。 */
    public BangumiEchConfigResolver.Bundle resolveConfig(List<String> dohUrls) throws IOException {
        return configResolver.resolve(dohUrls);
    }

    /** 忽略缓存重新获取 ECH 配置包。 */
    public BangumiEchConfigResolver.Bundle refreshConfig(List<String> dohUrls) throws IOException {
        return configResolver.refresh(dohUrls);
    }

    /**
     * 执行一次原始 HTTP/1.1 请求。
     *
     * @param host       内层 SNI / Host（例如 api.bgm.tv）
     * @param bundle     ECH 配置与边缘 IP
     * @param rawRequest 已序列化的 HTTP/1.1 请求
     * @param timeoutMs  进程整体超时
     * @return 原始响应字节 + 助手 ECH 状态
     */
    public Result execute(String host, BangumiEchConfigResolver.Bundle bundle,
                          byte[] rawRequest, long timeoutMs) throws IOException {
        String helper = locateHelper();
        List<String> ips = new ArrayList<>();
        for (String hint : bundle.ipv4Hints()) {
            if (StringUtils.hasText(hint) && !ips.contains(hint)) {
                ips.add(hint);
            }
        }
        if (ips.isEmpty()) {
            ips.addAll(FALLBACK_EDGE_IPS);
        }
        // 只接受 Cloudflare 边缘 IP，避免配置被篡改后把内层 SNI 发往任意主机。
        ips.removeIf(ip -> !looksLikeIpv4(ip));
        if (ips.isEmpty()) {
            ips.addAll(FALLBACK_EDGE_IPS);
        }

        List<String> command = List.of(helper, host, String.join(",", ips), bundle.hex());
        Process process;
        try {
            process = new ProcessBuilder(command).start();
        } catch (IOException e) {
            throw new IOException("无法启动 ECH 助手 " + helper + "：" + e.getMessage(), e);
        }

        CompletableFuture<byte[]> stdoutFuture = CompletableFuture.supplyAsync(() -> readBounded(process.getInputStream()));
        CompletableFuture<byte[]> stderrFuture = CompletableFuture.supplyAsync(() -> readBounded(process.getErrorStream()));

        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(rawRequest);
            stdin.flush();
        } catch (IOException e) {
            // 进程可能已经提前失败；下面统一用退出码/stderr 报错。
            log.debug("写入 ECH 助手 stdin 失败：{}", e.getMessage());
        }

        boolean finished;
        try {
            finished = process.waitFor(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("ECH 请求被中断", e);
        }
        if (!finished) {
            process.destroyForcibly();
            throw new IOException("ECH 请求超时（" + timeoutMs + " ms）");
        }

        byte[] stdout;
        byte[] stderr;
        try {
            stdout = stdoutFuture.get(2, TimeUnit.SECONDS);
            stderr = stderrFuture.get(2, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IOException("读取 ECH 助手输出失败：" + e.getMessage(), e);
        }
        String errText = new String(stderr, StandardCharsets.UTF_8).trim();
        String echStatus = extractEchStatus(errText);
        int exit = process.exitValue();
        if (exit != 0) {
            throw new EchHandshakeException("ECH 请求失败（退出码 " + exit + "）："
                    + (errText.isEmpty() ? "无错误输出" : errText));
        }
        if (!ECH_ACCEPTED.equals(echStatus)) {
            throw new EchHandshakeException("ECH 未被服务端接受（status=" + echStatus + "）：" + errText);
        }
        return new Result(stdout, echStatus);
    }

    /** 判断当前是否找得到助手可执行文件。 */
    public boolean isHelperAvailable() {
        try {
            locateHelper();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** 当前解析到的助手路径（找不到时抛异常）。 */
    public String locateHelper() throws IOException {
        String cached = resolvedHelperPath;
        if (cached != null && Files.isExecutable(Paths.get(cached))) {
            return cached;
        }
        synchronized (this) {
            if (resolvedHelperPath != null && Files.isExecutable(Paths.get(resolvedHelperPath))) {
                return resolvedHelperPath;
            }
            List<String> candidates = new ArrayList<>();
            if (StringUtils.hasText(configuredHelperPath)) {
                candidates.add(configuredHelperPath.trim());
            }
            String env = System.getenv("ANILINK_ECH_HELPER");
            if (StringUtils.hasText(env)) {
                candidates.add(env.trim());
            }
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            String exe = windows ? "ech-helper.exe" : "ech-helper";
            String bin = windows ? "anilink-ech-helper.exe" : "anilink-ech-helper";
            candidates.add(Paths.get("ech-helper", "target", "release", exe).toString());
            candidates.add(Paths.get("ech-helper", "target", "release", bin).toString());
            candidates.add(Paths.get("..", "ech-helper", "target", "release", exe).toString());
            candidates.add(Paths.get("..", "ech-helper", "target", "release", bin).toString());
            candidates.add(Paths.get("tools", "ech-helper", exe).toString());
            candidates.add(Paths.get("tools", "ech-helper", bin).toString());
            candidates.add(exe);
            candidates.add(bin);
            candidates.add(windows ? "C:\\Program Files\\AniLink\\" + bin : "/usr/local/bin/" + bin);
            candidates.add("/usr/local/bin/anilink-ech-helper");

            for (String candidate : candidates) {
                try {
                    Path path = Paths.get(candidate).toAbsolutePath().normalize();
                    if (Files.isRegularFile(path) && Files.isExecutable(path)) {
                        resolvedHelperPath = path.toString();
                        log.info("ECH 助手：{}", resolvedHelperPath);
                        return resolvedHelperPath;
                    }
                } catch (Exception ignored) {
                    // 尝试下一个候选路径
                }
            }
            throw new IOException("未找到 ECH 助手（anilink-ech-helper）。请先构建 ech-helper："
                    + "cd ech-helper && cargo build --release，或设置 ECH_HELPER_PATH / bangumi.ech.helper-path");
        }
    }

    private static boolean looksLikeIpv4(String ip) {
        if (ip == null || !ip.matches("^\\d{1,3}(\\.\\d{1,3}){3}$")) {
            return false;
        }
        for (String part : ip.split("\\.")) {
            try {
                int v = Integer.parseInt(part);
                if (v < 0 || v > 255) {
                    return false;
                }
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readBounded(InputStream in) {
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int n;
            while ((n = stream.read(buffer)) >= 0) {
                total += n;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new IOException("ECH 助手输出超过上限 " + MAX_RESPONSE_BYTES + " 字节");
                }
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static String extractEchStatus(String stderr) {
        for (String line : stderr.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("ECH status:")) {
                String value = trimmed.substring("ECH status:".length()).trim();
                int space = value.indexOf(' ');
                return space >= 0 ? value.substring(0, space) : value;
            }
        }
        return "Unknown";
    }

    /** 助手结果。 */
    public record Result(byte[] responseBytes, String echStatus) {
    }

    /** ECH 握手失败：调用方可刷新配置后重试一次。 */
    public static class EchHandshakeException extends IOException {
        public EchHandshakeException(String message) {
            super(message);
        }
    }
}
