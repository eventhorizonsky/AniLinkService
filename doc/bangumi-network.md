# Bangumi 网络方案与 NAS 图片缓存

## 三种方案

管理后台「站点配置 → Bangumi 网络方案」是三选一，图片下发方式随方案固定，不再单独提供容易冲突的下拉框：

| 方案 | 服务端访问 Bangumi | 浏览器取封面 |
| --- | --- | --- |
| **ECH（推荐）** | 真正的 TLS 1.3 Encrypted Client Hello；DoH 只用于取 `cloudflare-ech.com` 的 ECHConfigList | 走本站 `/api/images/bgm`，服务端经 ECH 回源并缓存到 NAS |
| **HTTP / SOCKS 代理** | 标准 OkHttp 经代理出站，SOCKS 由代理侧解析 DNS | 走本站 `/api/images/bgm`，服务端经同一代理回源并缓存到 NAS |
| **镜像站** | 请求配置的 api / next 镜像基址 | 客户端直连镜像图片 CDN，不占服务器带宽 |

「测试当前方案」使用**尚未保存的表单值**真实发起请求；ECH 的测试项会明确显示 `ECH Accepted`，不是只看 DoH 能否解析。

## 之前 ECH 为什么无效

旧实现把 **DoH（DNS-over-HTTPS）** 当成了 ECH：

1. 它只用 `JsonDohDns` 替换了目标域名的 A/AAAA 解析，TLS 握手仍然是普通 ClientHello，**真实 SNI 仍是明文**；
2. 没有读取任何 ECHConfigList，也没有 HPKE 加密内层 ClientHello；
3. 实测中 `doh.pub` / AliDNS 对 `api.bgm.tv`、`bgm.tv` 的 A 记录还会返回被污染的无关 IP，所以连"解析后直连"也不可靠。

因此旧方案失败不是参数没调对，而是**协议层根本没有 ECH**。当前实现改为：

1. 通过可配置的 DoH 端点查询 `cloudflare-ech.com` 的 HTTPS (type 65) 记录，取回 ECHConfigList 与 `ipv4hint`；
2. 由 `ech-helper`（Rust + Rustls）对 `api.bgm.tv` / `next.bgm.tv` / `lain.bgm.tv` 发起真正的 TLS 1.3 + ECH 握手，目标域名只作为内层 SNI，外层 SNI 使用 ECH 配置里的 `cloudflare-ech.com`；
3. 先完成握手并确认 `ECH Accepted`，再发送 HTTP 请求；如果服务端不接受 ECH，直接失败，**绝不降级成明文 SNI**；
4. 证书校验仍按真实内层域名（如 `api.bgm.tv`）进行，不关闭校验。

## 构建与部署 ECH 助手

Java 17/21 的标准 JSSE 和 OkHttp 都不支持 ECH，所以 ECH 握手由仓库内的小型 Rust 助手完成。

```bash
cd ech-helper
cargo build --release --locked
```

Windows 产物为 `ech-helper/target/release/anilink-ech-helper.exe`，Linux 为 `ech-helper/target/release/anilink-ech-helper`。后端会自动在以下位置查找：

- `bangumi.ech.helper-path` / 环境变量 `ECH_HELPER_PATH` / `ANILINK_ECH_HELPER`
- `ech-helper/target/release/`
- `/usr/local/bin/anilink-ech-helper`

`Dockerfile` 已增加 Rust 构建阶段，会把助手复制到运行镜像的 `/usr/local/bin/anilink-ech-helper`，部署时无需手工构建。

## NAS 图片缓存

- 缓存目录：`${media.data.root-dir}/bangumi-images`（Docker 默认在 `/data/media-data/bangumi-images`，即挂载到 NAS 的持久化卷内）。
- 数据库只存上游原始封面 URL；`AnimeService`、`AnimeFollowService`、播放历史等出站 VO 在组装时映射，切换方案不会改写数据库。
- 历史版本曾把镜像主机写进 `anime.image_url` / `anime_follow.image_url`；出站映射会把 `/pic/`、`/r/`、`/img/` 路径的历史镜像地址规范化回 `https://lain.bgm.tv`，再走缓存，避免升级后漏出缓存。
- 读取策略：新鲜文件直接出盘；过期文件先出盘、后台去重刷新；回源失败时用过期文件兜底；失败地址进入负缓存，避免反复打上游。
- 容量控制：元数据记录访问时间与命中次数，超过 `media.images.cache-max-mb` 按 LRU 淘汰。
- 「立即预热」会收集已入库番剧与全部追番封面，提前抓入缓存。

## 验证

```bash
# 单元测试（默认跳过真实网络用例）
cd api && mvn test

# 真实网络 ECH 验证：需要先构建助手
export ANILINK_ECH_LIVE_TEST=1
mvn -Dtest=BangumiEchLiveTest,BangumiNetworkDiagnosticsLiveTest test
```

`BangumiEchLiveTest` 验证 ECH 握手、`/v0` 接口、图片 CDN 与 AliDNS JSON 回退；`BangumiNetworkDiagnosticsLiveTest` 验证 Spring 诊断链路，以及 ECH 模式下图片经服务器缓存并落到 NAS 目录。

## 已知边界

- HTTP 代理支持用户名/密码（407 后补 Basic 头）；SOCKS 方案请使用无认证端口，当前没有实现 SOCKS5 用户名/密码协商。
- ECH 依赖 Cloudflare 边缘可达；如果当前网络直接阻断 Cloudflare 或 ECH 本身，页面测试会失败，此时应改用 HTTP/SOCKS 代理方案。
