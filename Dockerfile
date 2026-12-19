# ECH 助手：Java 17/21 的 JSSE / OkHttp 不支持 Encrypted Client Hello，
# 由 Rust + Rustls 完成真正的 TLS 1.3 + ECH 握手。
FROM rust:1.90-bookworm AS ech-helper
WORKDIR /build
RUN apt-get update && apt-get install -y --no-install-recommends cmake ninja-build nasm perl \
    && rm -rf /var/lib/apt/lists/*
COPY ech-helper/Cargo.toml ech-helper/Cargo.lock ./
COPY ech-helper/src ./src
RUN cargo build --release --locked

# 运行 Spring Boot 仅需 JRE（比 JDK 小）。须与 frostwire jlibtorrent 预编译 .so 的 glibc 匹配：
# `17-jdk` 无后缀时多为 Ubuntu noble；勿用 jammy，否则 JNI 会 LinkageError（Failed to load jlibtorrent）
FROM eclipse-temurin:17-jre-noble

COPY --from=ech-helper /build/target/release/anilink-ech-helper /usr/local/bin/anilink-ech-helper
RUN chmod +x /usr/local/bin/anilink-ech-helper

RUN apt-get update && apt-get install -y --no-install-recommends \
    ffmpeg \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# 与 README 推荐一致：-v <host>/data:/data、-v <host>/media:/media/anime
# H2 与默认 media.data.root-dir 使用相对路径 ./data/...，工作目录必须为 /
WORKDIR /

# 默认 H2；切 PostgreSQL 时覆盖为 pgsql 并设置 DB_*（见 README）
ENV DB_PROFILE=h2
# 字幕/缩略图/下载暂存等落在持久化卷 /data 下（可用 -e MEDIA_DATA_DIR=... 覆盖）
ENV MEDIA_DATA_DIR=/data/media-data
ENV LANG=C.UTF-8
ENV LANGUAGE=C.UTF-8
ENV LC_ALL=C.UTF-8

ADD api/target/ani-link-service.jar /app.jar

# 发布说明（release-please 生成的 changelog；dev 构建为占位内容）
COPY CHANGELOG.md /CHANGELOG.md

EXPOSE 8081

# 推荐挂载点；未 -v 时由引擎创建匿名卷，避免写满容器可写层
VOLUME ["/data", "/media/anime"]

ENTRYPOINT ["sh", "-c", "java -Djava.security.egd=file:/dev/./urandom -jar /app.jar"]
