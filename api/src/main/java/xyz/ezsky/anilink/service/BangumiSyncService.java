package xyz.ezsky.anilink.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import xyz.ezsky.anilink.model.entity.Anime;
import xyz.ezsky.anilink.model.entity.AnimeFollow;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.repository.AnimeFollowRepository;
import xyz.ezsky.anilink.repository.AnimeRepository;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Bangumi 自动同步编排服务。
 * <p>
 * 所有同步均为最大努力（best-effort）、异步执行、失败静默。
 * 绝不因为 Bangumi API 不可用或用户未绑定而影响本地功能。
 * </p>
 */
@Service
@Log4j2
public class BangumiSyncService {

    private static final int BANGUMI_TYPE_WISH = 1;    // 想看
    private static final int BANGUMI_TYPE_DONE = 2;    // 看过
    private static final int BANGUMI_TYPE_DOING = 3;   // 在看
    private static final int BANGUMI_TYPE_ON_HOLD = 4; // 搁置
    private static final int BANGUMI_TYPE_DROPPED = 5; // 抛弃

    private static final int EPISODE_TYPE_WATCHED = 2; // 看过

    @Autowired
    private BangumiApiService bangumiApiService;

    @Autowired
    private AnimeService animeService;

    @Autowired
    private AnimeRepository animeRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private AnimeFollowRepository animeFollowRepository;

    @Autowired
    private SiteConfigService siteConfigService;

    @Autowired
    private xyz.ezsky.anilink.service.bangumi.BangumiImageUrlService bangumiImageUrlService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 异步执行线程池，2 个核心线程，最大 4 线程，空闲 60 秒回收。
     */
    private final ExecutorService syncExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "bangumi-sync");
        t.setDaemon(true);
        return t;
    });

    /**
     * 剧集 ID 映射缓存。key = "subjectId:episodeNumber"，value = Bangumi episode ID。
     * 缓存 1 小时后过期。
     */
    private final ConcurrentHashMap<String, CachedEpisodeId> episodeIdCache = new ConcurrentHashMap<>();

    /**
     * 条目本篇剧集 ID -> 1-based 位置映射缓存。key = subjectId，缓存 1 小时。
     * legacy 进度接口和 v0 剧集收藏接口都复用这份映射，避免每次查询都重新拉剧集表。
     */
    private final ConcurrentHashMap<Long, CachedEpisodeList> episodeListCache = new ConcurrentHashMap<>();

    private static class CachedEpisodeList {
        final Map<Long, String> idToNumber;
        final long createdAt;

        CachedEpisodeList(Map<Long, String> idToNumber, long createdAt) {
            this.idToNumber = idToNumber;
            this.createdAt = createdAt;
        }

        boolean isExpired() {
            return System.currentTimeMillis() - createdAt > 3600_000;
        }
    }

    private static class CachedEpisodeId {
        final Long episodeId;
        final double sort;
        final String name;
        final String nameCn;
        final String airdate;
        final long createdAt;

        CachedEpisodeId(Long episodeId) {
            this(episodeId, 0, null, null, null);
        }

        CachedEpisodeId(Long episodeId, double sort, String name, String nameCn, String airdate) {
            this.episodeId = episodeId;
            this.sort = sort;
            this.name = name;
            this.nameCn = nameCn;
            this.airdate = airdate;
            this.createdAt = System.currentTimeMillis();
        }

        boolean isExpired() {
            return System.currentTimeMillis() - createdAt > 3600_000; // 1 小时
        }
    }

    // ==================== 公开方法 ====================

    /**
     * 获取当前用户对某番剧已标记"看过"（type=2）的本地集数列表。
     * <p>
     * 通过 Bangumi 剧集收藏接口拉取已看剧集 ID 集合，再按"本篇列表位置"
     * 映射回本地集数（1..N），与 syncEpisodeWatched 的映射规则保持一致。
     * 未绑定 / 未关联条目 / 接口异常时返回 available=false，调用方静默忽略。
     *
     * @param userId  本地用户 ID
     * @param animeId 本地番剧 ID（弹弹 animeId）
     * @return map with keys: available, subjectId (成功时), watched (本地集数列表),
     *         total, message (失败时)
     */
    public Map<String, Object> getAnimeWatchedEpisodes(Long userId, Long animeId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("available", false);

        String accessToken = getBangumiAccessToken(userId);
        if (accessToken == null) {
            result.put("message", "未绑定 Bangumi 账号");
            return result;
        }
        Long subjectId = getBangumiSubjectId(animeId);
        if (subjectId == null) {
            result.put("message", "番剧未关联 Bangumi 条目");
            return result;
        }
        result.put("subjectId", subjectId);

        try {
            // 0. 优先使用官方客户端同款的 legacy 收视进度接口（一次请求返回精确的已看集数）。
            //    已绑定用户本来就持有 access token，经已配置代理访问通常 0.5~1 秒返回。
            Optional<User> userOpt = userService.findById(userId);
            String username = userOpt.map(User::getBangumiUsername).orElse(null);
            if (StringUtils.hasText(username)) {
                ResponseEntity<String> legacy = bangumiApiService.getUserProgressLegacy(
                        username, subjectId, accessToken);
                if (legacy.getStatusCode().is2xxSuccessful() && StringUtils.hasText(legacy.getBody())) {
                    JsonNode legacyRoot = objectMapper.readTree(legacy.getBody());
                    JsonNode progress = null;
                    if (legacyRoot.isArray()) {
                        for (JsonNode item : legacyRoot) {
                            if (item.path("subject_id").asLong(-1) == subjectId) {
                                progress = item;
                                break;
                            }
                        }
                    } else if (legacyRoot.isObject()) {
                        progress = legacyRoot;
                    }
                    JsonNode eps = progress == null ? null : progress.get("eps");
                    if (eps != null && eps.isArray()) {
                        Set<Long> legacyWatchedIds = new HashSet<>();
                        for (JsonNode ep : eps) {
                            JsonNode status = ep.path("status");
                            int statusId = status.path("id").asInt(-1);
                            String urlName = status.path("url_name").asText("");
                            String cnName = status.path("cn_name").asText("");
                            boolean watched = statusId == EPISODE_TYPE_WATCHED
                                    || "watched".equalsIgnoreCase(urlName)
                                    || "看过".equals(cnName);
                            long episodeId = ep.path("id").asLong(-1);
                            if (watched && episodeId > 0) {
                                legacyWatchedIds.add(episodeId);
                            }
                        }
                        Map<Long, String> idToNumber = getEpisodeIdToNumberMap(subjectId);
                        if (idToNumber != null) {
                            List<String> watchedNumbers = legacyWatchedIds.stream()
                                    .map(idToNumber::get)
                                    .filter(Objects::nonNull)
                                    .sorted(Comparator.comparingInt(Integer::parseInt))
                                    .collect(Collectors.toList());
                            result.put("available", true);
                            result.put("watched", watchedNumbers);
                            result.put("total", watchedNumbers.size());
                            result.put("source", "legacy-progress");
                            return result;
                        }
                    }
                }
            }

            // 1. 分页拉取用户剧集收藏，收集"看过"(type=2) 的剧集 ID
            Set<Long> watchedEpisodeIds = new HashSet<>();
            int offset = 0;
            int pageSize = 1000;
            while (true) {
                ResponseEntity<String> response = bangumiApiService.getUserSubjectEpisodeCollection(
                        accessToken, subjectId, offset, pageSize);
                int status = response.getStatusCode().value();
                if (status == 401) {
                    result.put("message", "Bangumi Token 已过期或无效");
                    return result;
                }
                if (status == 404) {
                    // 条目未收藏：视为没有任何已看剧集
                    result.put("available", true);
                    result.put("watched", List.of());
                    result.put("total", 0);
                    return result;
                }
                if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
                    result.put("message", "Bangumi API 返回错误: HTTP " + status);
                    return result;
                }

                JsonNode root = objectMapper.readTree(response.getBody());
                JsonNode data = root.get("data");
                if (data == null || !data.isArray()) {
                    break;
                }
                for (JsonNode item : data) {
                    if (item.path("type").asInt(-1) == EPISODE_TYPE_WATCHED) {
                        long epId = item.path("episode").path("id").asLong(-1);
                        if (epId > 0) {
                            watchedEpisodeIds.add(epId);
                        }
                    }
                }
                if (data.size() < pageSize) {
                    break;
                }
                offset += pageSize;
            }

            if (watchedEpisodeIds.isEmpty()) {
                result.put("available", true);
                result.put("watched", List.of());
                result.put("total", 0);
                return result;
            }

            // 2. 拉取本篇剧集列表（按 sort 排序），建立 epId -> 集数(位置) 映射
            Map<Long, String> idToNumber = getEpisodeIdToNumberMap(subjectId);
            if (idToNumber == null) {
                result.put("message", "获取 Bangumi 剧集列表失败");
                return result;
            }

            List<String> watchedNumbers = watchedEpisodeIds.stream()
                    .map(idToNumber::get)
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparingInt(Integer::parseInt))
                    .collect(Collectors.toList());

            result.put("available", true);
            result.put("watched", watchedNumbers);
            result.put("total", watchedNumbers.size());
            return result;
        } catch (Exception e) {
            log.warn("Failed to fetch watched episodes for userId={}, animeId={}: {}",
                    userId, animeId, e.getMessage());
            result.put("message", "获取已看剧集失败: " + e.getMessage());
            return result;
        }
    }

    /**
     * Get Bangumi episode comments (tucao box) for a local anime episode.
     * <p>
     * Resolves the Bangumi subject from the local anime record, maps the dandan
     * episode number to a Bangumi episode by its position in the main-episode
     * (type=0) list (instead of matching sort/ep values), then fetches the
     * comments from Bangumi.
     *
     * @param animeId       local anime id (dandan animeId)
     * @param episodeNumber dandan episode number, e.g. "1"
     * @return map with keys: available, message (on failure), subjectId,
     *         episodeId, episode, comments (on success)
     */
    public Map<String, Object> getEpisodeCommentsForAnime(Long animeId, String episodeNumber) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (animeId == null || !StringUtils.hasText(episodeNumber)) {
            result.put("available", false);
            result.put("message", "Missing animeId or episodeNumber");
            return result;
        }

        Long subjectId = getBangumiSubjectId(animeId);
        if (subjectId == null) {
            result.put("available", false);
            result.put("message", "Anime is not linked to a Bangumi subject");
            return result;
        }
        result.put("subjectId", subjectId);
        // 图片 CDN 基地址：跟随 api.bgm.tv 镜像配置（https://api.xxx -> https://lain.xxx）
        result.put("imageBaseUrl", resolveBangumiImageBase());

        JsonNode matchedEpisode = resolveBangumiEpisode(subjectId, episodeNumber);
        if (matchedEpisode == null) {
            result.put("available", false);
            result.put("message", "No matching Bangumi episode found for episodeNumber=" + episodeNumber);
            return result;
        }

        long bangumiEpisodeId = matchedEpisode.path("id").asLong(-1);
        if (bangumiEpisodeId <= 0) {
            result.put("available", false);
            result.put("message", "Matched Bangumi episode has no id");
            return result;
        }
        result.put("episodeId", bangumiEpisodeId);

        Map<String, Object> episodeInfo = new LinkedHashMap<>();
        episodeInfo.put("id", bangumiEpisodeId);
        episodeInfo.put("sort", matchedEpisode.path("sort").asDouble(0));
        episodeInfo.put("name", matchedEpisode.path("name").asText(null));
        episodeInfo.put("nameCn", matchedEpisode.path("name_cn").asText(null));
        episodeInfo.put("airdate", matchedEpisode.path("airdate").asText(null));
        result.put("episode", episodeInfo);

        String raw = bangumiApiService.getEpisodeComments(bangumiEpisodeId);
        if (!StringUtils.hasText(raw)) {
            result.put("available", false);
            result.put("message", "Failed to fetch Bangumi episode comments");
            return result;
        }

        try {
            JsonNode parsed = objectMapper.readTree(raw);
            if (parsed != null && parsed.isArray()) {
                result.put("comments", objectMapper.readValue(raw, Object.class));
                result.put("available", true);
            } else {
                // Some mirrors return HTTP 200 with a Bangumi error body such as
                // {"request": "...", "code": 404, "error": "Not Found"}.
                String code = parsed != null ? parsed.path("code").asText("") : "";
                String error = parsed != null ? parsed.path("error").asText("") : "";
                log.warn("Bangumi episode comments returned error for episodeId={}: code={}, error={}",
                        bangumiEpisodeId, code, error);
                result.put("available", false);
                result.put("message", StringUtils.hasText(error)
                        ? "Bangumi: " + error
                        : "Failed to fetch Bangumi episode comments");
            }
        } catch (Exception e) {
            log.warn("Failed to parse Bangumi episode comments for episodeId={}", bangumiEpisodeId, e);
            result.put("available", false);
            result.put("message", "Failed to parse Bangumi episode comments");
        }
        return result;
    }

    /**
     * Resolve a dandan episode number to the matching Bangumi episode node.
     * <p>
     * The episode is picked by its position in the ordered Bangumi main-episode
     * list (episodeNumber 1 -> first item), not by matching sort or ep fields.
     * Some subjects keep a global sort numbering across seasons (e.g. Re:Zero
     * S4E1 has sort=47) while dandan restarts episodeNumber at 1.
     */
    /**
     * 获取条目的「Bangumi 剧集 ID -> 正片 1-based 位置」映射（按 episodes 数组的 sort 排序）。
     * 缓存 1 小时；同时预热 {@link #episodeIdCache}，让单集同步映射也命中缓存。
     */
    private Map<Long, String> getEpisodeIdToNumberMap(Long subjectId) {
        CachedEpisodeList cachedList = episodeListCache.get(subjectId);
        if (cachedList != null && !cachedList.isExpired()) {
            return cachedList.idToNumber;
        }
        try {
            ResponseEntity<String> response = bangumiApiService.getEpisodes(subjectId, 0, 200, 0);
            if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
                log.warn("Bangumi getEpisodes failed: HTTP {} for subjectId={}",
                        response.getStatusCode().value(), subjectId);
                return null;
            }
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode data = root.get("data");
            if (data == null || !data.isArray()) {
                log.warn("Bangumi getEpisodes returned unexpected format for subjectId={}", subjectId);
                return null;
            }
            List<JsonNode> eps = new ArrayList<>();
            data.forEach(eps::add);
            eps.sort(Comparator.comparingDouble(e -> e.path("sort").asDouble(0)));
            Map<Long, String> idToNumber = new HashMap<>();
            for (int i = 0; i < eps.size(); i++) {
                JsonNode ep = eps.get(i);
                long epId = ep.path("id").asLong(-1);
                if (epId <= 0) continue;
                String number = String.valueOf(i + 1);
                idToNumber.put(epId, number);
                episodeIdCache.put(subjectId + ":order:" + number, new CachedEpisodeId(
                        epId,
                        ep.path("sort").asDouble(0),
                        ep.path("name").asText(null),
                        ep.path("name_cn").asText(null),
                        ep.path("airdate").asText(null)));
            }
            episodeListCache.put(subjectId, new CachedEpisodeList(idToNumber, System.currentTimeMillis()));
            return idToNumber;
        } catch (Exception e) {
            log.warn("Bangumi episode id mapping failed for subjectId={}: {}", subjectId, e.getMessage());
            return null;
        }
    }

    private JsonNode resolveBangumiEpisode(Long subjectId, String episodeNumber) {
        int targetNumber;
        try {
            targetNumber = Integer.parseInt(episodeNumber.trim());
        } catch (Exception e) {
            return null;
        }
        if (targetNumber < 1) {
            return null;
        }

        String cacheKey = subjectId + ":order:" + targetNumber;
        CachedEpisodeId cached = episodeIdCache.get(cacheKey);
        if (cached != null && !cached.isExpired()) {
            ObjectNode stub = objectMapper.createObjectNode();
            stub.put("id", cached.episodeId);
            stub.put("sort", cached.sort);
            if (cached.name != null) stub.put("name", cached.name);
            if (cached.nameCn != null) stub.put("name_cn", cached.nameCn);
            if (cached.airdate != null) stub.put("airdate", cached.airdate);
            return stub;
        }

        try {
            ResponseEntity<String> response = bangumiApiService.getEpisodes(subjectId, 0, 200, 0);
            if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
                log.warn("Bangumi getEpisodes failed: HTTP {} for subjectId={}",
                        response.getStatusCode().value(), subjectId);
                return null;
            }

            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode data = root.get("data");
            if (data == null || !data.isArray()) {
                log.warn("Bangumi getEpisodes returned unexpected format for subjectId={}", subjectId);
                return null;
            }

            List<JsonNode> eps = new ArrayList<>();
            for (JsonNode ep : data) {
                eps.add(ep);
            }
            eps.sort(Comparator.comparingDouble(e -> e.path("sort").asDouble(0)));

            if (targetNumber <= eps.size()) {
                JsonNode matched = eps.get(targetNumber - 1);
                long epId = matched.path("id").asLong(-1);
                if (epId > 0) {
                    episodeIdCache.put(cacheKey, new CachedEpisodeId(
                            epId,
                            matched.path("sort").asDouble(0),
                            matched.path("name").asText(null),
                            matched.path("name_cn").asText(null),
                            matched.path("airdate").asText(null)));
                    return matched;
                }
            }

            // 纯按 episodes 数组的索引顺序匹配，不回退到 ep/集数标签匹配，
            // 避免在正片编号不从 1 开始的番剧里把"位置"误当成"集数"使用。
            return null;
        } catch (Exception e) {
            log.warn("Bangumi episode order mapping failed for subjectId={}, episodeNumber={}: {}",
                    subjectId, episodeNumber, e.getMessage());
            return null;
        }
    }

    /**
     * 将追番状态变更同步到 Bangumi。
     * 异步执行，失败静默。
     *
     * @param userId      本地用户 ID
     * @param animeId     本地番剧 ID（弹弹 animeId）
     * @param localStatus 本地追番状态（watching/completed/dropped）
     */
    public void syncFollowStatusToBangumi(Long userId, Long animeId, String localStatus) {
        CompletableFuture.runAsync(() -> {
            try {
                doSyncFollowStatus(userId, animeId, localStatus);
            } catch (Exception e) {
                log.warn("Bangumi sync failed: follow status for userId={}, animeId={}, status={}: {}",
                        userId, animeId, localStatus, e.getMessage());
            }
        }, syncExecutor);
    }

    /**
     * 本地放弃追番时同步到 Bangumi。
     * <p>
     * 官方公开/私人 API（dist.json、openapi.json）均未提供删除收藏的操作，
     * 因此降级为将 Bangumi 收藏标记为"抛弃"（type=5）。
     * 异步执行，失败静默。
     *
     * @param userId           本地用户 ID
     * @param animeId          本地番剧 ID（可为 null，用于兜底反查 subjectId）
     * @param bangumiSubjectId 追番记录上的 Bangumi subjectId（可为 null，会通过 animeId 反查）
     */
    public void syncUnfollowToBangumi(Long userId, Long animeId, Long bangumiSubjectId) {
        CompletableFuture.runAsync(() -> {
            try {
                doSyncUnfollow(userId, animeId, bangumiSubjectId);
            } catch (Exception e) {
                log.warn("Bangumi sync failed: unfollow for userId={}, animeId={}, subjectId={}: {}",
                        userId, animeId, bangumiSubjectId, e.getMessage());
            }
        }, syncExecutor);
    }

    /**
     * 将单集"已看"状态同步到 Bangumi。
     * 异步执行，失败静默。
     *
     * @param userId        本地用户 ID
     * @param animeId       本地番剧 ID
     * @param episodeNumber 集数（如 "5"）
     */
    public Map<String, Object> syncEpisodeWatchedToBangumi(Long userId, Long animeId, String episodeNumber) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            boolean ok = doSyncEpisodeWatched(userId, animeId, episodeNumber);
            result.put("success", ok);
            result.put("message", ok ? "已同步到 Bangumi" : "Bangumi 同步失败");
        } catch (Exception e) {
            log.warn("Bangumi sync failed: episode watched for userId={}, animeId={}, episodeNumber={}: {}",
                    userId, animeId, episodeNumber, e.getMessage());
            result.put("success", false);
            result.put("message", "Bangumi 同步失败: " + e.getMessage());
        }
        return result;
    }

    /**
     * 从 Bangumi 拉取用户的所有动画收藏，同步到本地追番。
     * 以 Bangumi 数据为准：同一 subjectId 如果本地已有记录则覆盖状态。
     *
     * @param userId 本地用户 ID
     * @return 同步结果摘要 Map
     */
    public Map<String, Object> pullBangumiCollections(Long userId) {
        Map<String, Object> result = new LinkedHashMap<>();
        int total = 0, created = 0, updated = 0, skipped = 0;
        List<String> errors = new ArrayList<>();

        // 1. 验证 Bangumi 账号绑定
        String accessToken = getBangumiAccessToken(userId);
        if (accessToken == null) {
            result.put("success", false);
            result.put("message", "未绑定 Bangumi 账号");
            return result;
        }
        Optional<User> userOpt = userService.findById(userId);
        String username = userOpt.map(User::getBangumiUsername).orElse(null);
        if (!StringUtils.hasText(username)) {
            result.put("success", false);
            result.put("message", "Bangumi 账号信息不完整");
            return result;
        }

        // 2. 预加载本地番剧库的 subjectId -> animeId 映射。
        //    同步时只做本地匹配，不再批量调用弹弹接口，避免触发风控。
        Map<Long, Long> subjectToAnimeId = new HashMap<>();
        for (Anime anime : animeRepository.findAll()) {
            if (anime.getBangumiSubjectId() != null) {
                subjectToAnimeId.putIfAbsent(anime.getBangumiSubjectId(), anime.getAnimeId());
            }
        }

        // 3. 分页拉取 Bangumi 动画收藏（subject_type=2）
        int offset = 0;
        int limit = 50;
        try {
            while (true) {
                ResponseEntity<String> response = bangumiApiService.getUserCollections(
                        accessToken, username, 2, null, limit, offset);
                if (!response.getStatusCode().is2xxSuccessful()) {
                    result.put("success", false);
                    result.put("message", "Bangumi API 返回错误: HTTP " + response.getStatusCode().value());
                    return result;
                }
                JsonNode root = objectMapper.readTree(response.getBody());
                JsonNode data = root.get("data");
                if (data == null || !data.isArray() || data.size() == 0) break;
                total += data.size();

                for (JsonNode item : data) {
                    try {
                        Long subjectId = item.get("subject_id").asLong();
                        int bgmType = item.get("type").asInt(3);
                        String localStatus = mapBangumiTypeToLocalStatus(bgmType);

                        // 从 Bangumi 返回中提取标题和封面
                        String title = null;
                        String imageUrl = null;
                        if (item.has("subject")) {
                            JsonNode subject = item.get("subject");
                            title = subject.has("name_cn") && !subject.get("name_cn").isNull()
                                    ? subject.get("name_cn").asText()
                                    : subject.has("name") ? subject.get("name").asText() : null;
                            if (subject.has("images") && subject.get("images").has("common")) {
                                imageUrl = subject.get("images").get("common").asText();
                            }
                        }

                        // 仅按本地番剧库匹配；查不到则保持未绑定，由用户点击时再触发查询
                        Long localAnimeId = subjectToAnimeId.get(subjectId);

                        // 查找已有记录：优先按 subjectId 匹配，其次按 animeId
                        Optional<AnimeFollow> existing = Optional.empty();
                        if (localAnimeId != null) {
                            existing = animeFollowRepository.findByUserIdAndAnimeId(userId, localAnimeId);
                        }
                        if (existing.isEmpty()) {
                            // 按 bangumi_subject_id 查找
                            List<AnimeFollow> allFollows = animeFollowRepository.findByUserIdOrderByUpdatedAtDesc(userId);
                            existing = allFollows.stream()
                                    .filter(f -> subjectId.equals(f.getBangumiSubjectId()))
                                    .findFirst();
                        }

                        if (existing.isPresent()) {
                            AnimeFollow follow = existing.get();
                            follow.setStatus(localStatus);
                            follow.setBangumiSubjectId(subjectId);
                            if (localAnimeId != null) follow.setAnimeId(localAnimeId);
                            if (title != null && (follow.getAnimeTitle() == null || follow.getAnimeTitle().isBlank())) {
                                follow.setAnimeTitle(title);
                            }
                            // 封面以 Bangumi 返回为准（比弹弹的清晰），同步时直接覆盖
                            if (imageUrl != null && !imageUrl.isBlank()) {
                                follow.setImageUrl(imageUrl);
                            }
                            follow.setUpdatedAt(LocalDateTime.now());
                            animeFollowRepository.save(follow);
                            updated++;
                        } else {
                            // 未匹配也入库
                            AnimeFollow follow = new AnimeFollow();
                            follow.setUserId(userId);
                            follow.setAnimeId(localAnimeId);
                            follow.setBangumiSubjectId(subjectId);
                            follow.setAnimeTitle(title != null ? title : "未知番剧");
                            follow.setImageUrl(imageUrl);
                            follow.setStatus(localStatus);
                            animeFollowRepository.save(follow);
                            created++;
                        }
                    } catch (Exception e) {
                        log.warn("Failed to sync Bangumi collection item: subjectId={}",
                                item.has("subject_id") ? item.get("subject_id").asText() : "?", e);
                        errors.add("处理收藏条目失败: " + e.getMessage());
                        skipped++;
                    }
                }

                // 检查是否还有下一页
                if (data.size() < limit) break;
                offset += limit;
            }
        } catch (Exception e) {
            log.error("Failed to pull Bangumi collections for userId={}", userId, e);
            result.put("success", false);
            result.put("message", "拉取 Bangumi 收藏失败: " + e.getMessage());
            return result;
        }

        // 兜底：清理历史污染数据（animeId / subjectId 重复的追番记录）
        int mergedDuplicates = 0;
        try {
            mergedDuplicates = mergeDuplicateFollows(userId);
        } catch (Exception e) {
            log.warn("Failed to merge duplicate follows for userId={}: {}", userId, e.getMessage());
        }

        result.put("success", true);
        result.put("total", total);
        result.put("created", created);
        result.put("updated", updated);
        result.put("skipped", skipped);
        result.put("mergedDuplicates", mergedDuplicates);
        if (!errors.isEmpty()) result.put("errors", errors);
        return result;
    }

    /**
     * 兜底清理：合并当前用户重复的追番记录。
     * 主要处理上线前因接口异常、后续再匹配等产生的污染数据：
     * 1) animeId 相同的多条记录合并为一条；
     * 2) bangumiSubjectId 相同（含 animeId 为空）的残留记录合并。
     * 在同步完成后调用，同时供追番查询路径调用，实现查询即自愈。
     *
     * @return 合并时删除的重复记录条数
     */
    public int mergeDuplicateFollows(Long userId) {
        int removed = 0;

        // 1. 按 animeId 分组去重
        Map<Long, List<AnimeFollow>> byAnimeId = animeFollowRepository
                .findByUserIdOrderByUpdatedAtDesc(userId).stream()
                .filter(f -> f.getAnimeId() != null)
                .collect(Collectors.groupingBy(AnimeFollow::getAnimeId));
        for (List<AnimeFollow> group : byAnimeId.values()) {
            if (group.size() > 1) {
                removed += mergeFollowGroup(group);
            }
        }

        // 2. 按 bangumiSubjectId 分组去重（覆盖 animeId 为空但 subjectId 相同的残留记录）
        Map<Long, List<AnimeFollow>> bySubjectId = animeFollowRepository
                .findByUserIdOrderByUpdatedAtDesc(userId).stream()
                .filter(f -> f.getBangumiSubjectId() != null)
                .collect(Collectors.groupingBy(AnimeFollow::getBangumiSubjectId));
        for (List<AnimeFollow> group : bySubjectId.values()) {
            if (group.size() > 1) {
                removed += mergeFollowGroup(group);
            }
        }
        return removed;
    }

    /**
     * 合并一组重复追番：保留最完整的一条，其余删除并把缺失字段合并到保留记录上。
     *
     * @return 删除的记录条数
     */
    private int mergeFollowGroup(List<AnimeFollow> group) {
        // 保留优先级：有 subjectId > 有 animeId > updatedAt 更新 > id 更小
        Comparator<AnimeFollow> comparator = Comparator
                .comparing((AnimeFollow f) -> f.getBangumiSubjectId() != null)
                .thenComparing(f -> f.getAnimeId() != null)
                .thenComparing(AnimeFollow::getUpdatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(AnimeFollow::getId, Comparator.reverseOrder());
        AnimeFollow primary = group.stream().max(comparator).orElse(null);
        if (primary == null) return 0;

        int removed = 0;
        for (AnimeFollow other : group) {
            if (other.getId().equals(primary.getId())) continue;
            mergeFollowFields(primary, other);
            animeFollowRepository.delete(other);
            removed++;
        }
        if (removed > 0) {
            primary.setUpdatedAt(LocalDateTime.now());
            animeFollowRepository.save(primary);
            log.info("Merged {} duplicate follow records into followId={} for userId={}",
                    removed, primary.getId(), primary.getUserId());
        }
        return removed;
    }

    /**
     * 将 other 的字段合并到 primary（仅补充 primary 缺失的字段）。
     */
    private void mergeFollowFields(AnimeFollow primary, AnimeFollow other) {
        if (primary.getAnimeId() == null) primary.setAnimeId(other.getAnimeId());
        if (primary.getBangumiSubjectId() == null) primary.setBangumiSubjectId(other.getBangumiSubjectId());
        if (!StringUtils.hasText(primary.getAnimeTitle()) && StringUtils.hasText(other.getAnimeTitle())) {
            primary.setAnimeTitle(other.getAnimeTitle());
        }
        if (!StringUtils.hasText(primary.getImageUrl()) && StringUtils.hasText(other.getImageUrl())) {
            primary.setImageUrl(other.getImageUrl());
        }
        if (!StringUtils.hasText(primary.getTags()) && StringUtils.hasText(other.getTags())) {
            primary.setTags(other.getTags());
        }
        if (primary.getFollowAt() == null
                || (other.getFollowAt() != null && other.getFollowAt().isBefore(primary.getFollowAt()))) {
            primary.setFollowAt(other.getFollowAt());
        }
    }

    /**
     * 将 Bangumi 收藏类型映射为本地追番状态。
     */
    private String mapBangumiTypeToLocalStatus(int bgmType) {
        return switch (bgmType) {
            case 1 -> "wish";
            case 2 -> "watched";
            case 3 -> "watching";
            case 4 -> "on_hold";
            case 5 -> "dropped";
            default -> "wish";
        };
    }

    // ==================== 私有实现 ====================

    /**
     * 同步追番状态到 Bangumi 收藏。
     */
    private void doSyncFollowStatus(Long userId, Long animeId, String localStatus) {
        // 1. 获取用户 access token
        String accessToken = getBangumiAccessToken(userId);
        if (accessToken == null) {
            log.debug("Bangumi sync skipped: no access token for userId={}", userId);
            return;
        }

        // 2. 获取 Bangumi subject ID
        Long subjectId = getBangumiSubjectId(animeId);
        if (subjectId == null) {
            log.debug("Bangumi sync skipped: no bangumiSubjectId for animeId={}", animeId);
            return;
        }

        // 3. 映射状态
        Integer bangumiType = mapLocalStatusToBangumiType(localStatus);
        if (bangumiType == null) {
            log.debug("Bangumi sync skipped: unknown localStatus={}", localStatus);
            return;
        }

        // 4. 调用 Bangumi API
        String payload = "{\"type\":" + bangumiType + "}";
        ResponseEntity<String> response = bangumiApiService.postUserCollection(accessToken, subjectId, payload);

        if (response.getStatusCode().is2xxSuccessful()) {
            log.info("Bangumi sync success: userId={}, animeId={}, subjectId={}, status={} -> type={}",
                    userId, animeId, subjectId, localStatus, bangumiType);
            // 标记"看过"时，批量将所有本篇剧集也标记为看过
            if (bangumiType == BANGUMI_TYPE_DONE) {
                batchMarkAllEpisodesWatched(accessToken, subjectId);
            }
        } else if (response.getStatusCode().value() == 401) {
            log.warn("Bangumi sync failed: token expired for userId={}", userId);
        } else {
            log.warn("Bangumi sync failed: HTTP {} for userId={}, subjectId={}, payload={}",
                    response.getStatusCode().value(), userId, subjectId, payload);
        }
    }

    /**
     * 将本地"放弃追番"同步为 Bangumi 收藏的"抛弃"状态（type=5）。
     */
    private void doSyncUnfollow(Long userId, Long animeId, Long bangumiSubjectId) {
        // 1. 获取用户 access token
        String accessToken = getBangumiAccessToken(userId);
        if (accessToken == null) {
            log.debug("Bangumi unfollow sync skipped: no access token for userId={}", userId);
            return;
        }

        // 2. 确定 Bangumi subject ID：优先用追番记录上的，缺失时通过 animeId 反查
        if (bangumiSubjectId == null && animeId != null) {
            bangumiSubjectId = getBangumiSubjectId(animeId);
        }
        if (bangumiSubjectId == null) {
            log.debug("Bangumi unfollow sync skipped: no bangumiSubjectId for userId={}, animeId={}",
                    userId, animeId);
            return;
        }

        // 3. 调用"修改收藏"接口，把收藏标记为"抛弃"。
        //    使用 PATCH 而非 POST：未收藏时返回 404 直接跳过，避免误新建一条"抛弃"收藏。
        String payload = "{\"type\":" + BANGUMI_TYPE_DROPPED + "}";
        ResponseEntity<String> response = bangumiApiService.patchUserCollection(accessToken, bangumiSubjectId, payload);

        if (response.getStatusCode().is2xxSuccessful()) {
            log.info("Bangumi unfollow sync success: userId={}, animeId={}, subjectId={} -> type={} (dropped)",
                    userId, animeId, bangumiSubjectId, BANGUMI_TYPE_DROPPED);
        } else if (response.getStatusCode().value() == 401) {
            log.warn("Bangumi unfollow sync failed: token expired for userId={}", userId);
        } else if (response.getStatusCode().value() == 404) {
            log.debug("Bangumi unfollow sync skipped: subject not collected for userId={}, subjectId={}",
                    userId, bangumiSubjectId);
        } else {
            log.warn("Bangumi unfollow sync failed: HTTP {} for userId={}, subjectId={}, payload={}",
                    response.getStatusCode().value(), userId, bangumiSubjectId, payload);
        }
    }

    /**
     * 同步单集"已看"状态到 Bangumi。
     */
    private boolean doSyncEpisodeWatched(Long userId, Long animeId, String episodeNumber) {
        // 1. 获取用户 access token
        String accessToken = getBangumiAccessToken(userId);
        if (accessToken == null) {
            log.debug("Bangumi episode sync skipped: no access token for userId={}", userId);
            return false;
        }

        // 2. 获取 Bangumi subject ID
        Long subjectId = getBangumiSubjectId(animeId);
        if (subjectId == null) {
            log.debug("Bangumi episode sync skipped: no bangumiSubjectId for animeId={}", animeId);
            return false;
        }

        // 3. 按 episodes 数组中的索引顺序匹配 Bangumi 剧集 ID（与获取单集吐槽保持一致），
        //    而非按 ep/集数字段匹配。
        JsonNode matchedEpisode = resolveBangumiEpisode(subjectId, episodeNumber);
        if (matchedEpisode == null) {
            log.warn("Bangumi episode sync skipped: cannot map episodeNumber={} for subjectId={}",
                    episodeNumber, subjectId);
            return false;
        }
        Long bangumiEpisodeId = matchedEpisode.path("id").asLong(-1);
        if (bangumiEpisodeId <= 0) {
            log.warn("Bangumi episode sync skipped: matched episode has no id for subjectId={}", subjectId);
            return false;
        }

        // 4. 标记剧集为"看过"
        String payload = "{\"type\":" + EPISODE_TYPE_WATCHED + "}";
        ResponseEntity<String> response = bangumiApiService.putUserEpisodeCollection(
                accessToken, bangumiEpisodeId, payload);

        if (response.getStatusCode().is2xxSuccessful()) {
            log.info("Bangumi episode sync success: userId={}, subjectId={}, episodeNumber={}, bgmEpisodeId={}",
                    userId, subjectId, episodeNumber, bangumiEpisodeId);
            return true;
        }

        // 5. 如果返回 400，可能是条目尚未收藏，先创建"在看"收藏再重试
        if (response.getStatusCode().value() == 400) {
            log.debug("Bangumi episode sync: subject not collected yet, creating 在看 collection first. subjectId={}", subjectId);
            String collectPayload = "{\"type\":" + BANGUMI_TYPE_DOING + "}";
            ResponseEntity<String> collectResp = bangumiApiService.postUserCollection(
                    accessToken, subjectId, collectPayload);
            if (collectResp.getStatusCode().is2xxSuccessful() || collectResp.getStatusCode().value() == 204) {
                // 收藏创建成功，重试标记剧集
                ResponseEntity<String> retryResp = bangumiApiService.putUserEpisodeCollection(
                        accessToken, bangumiEpisodeId, payload);
                if (retryResp.getStatusCode().is2xxSuccessful()) {
                    log.info("Bangumi episode sync success (after auto-collect): userId={}, subjectId={}, episodeNumber={}",
                            userId, subjectId, episodeNumber);
                    return true;
                } else {
                    log.warn("Bangumi episode sync failed after auto-collect: HTTP {} for episodeId={}",
                            retryResp.getStatusCode().value(), bangumiEpisodeId);
                }
            } else {
                log.warn("Bangumi episode sync failed: cannot auto-collect subjectId={}, HTTP {}",
                        subjectId, collectResp.getStatusCode().value());
            }
            return false;
        }

        if (response.getStatusCode().value() == 401) {
            log.warn("Bangumi episode sync failed: token expired for userId={}", userId);
        } else {
            log.warn("Bangumi episode sync failed: HTTP {} for episodeId={}",
                    response.getStatusCode().value(), bangumiEpisodeId);
        }
        return false;
    }

    // ==================== 辅助方法 ====================

    /**
     * 获取用户的 Bangumi access token。
     */
    private String getBangumiAccessToken(Long userId) {
        Optional<User> userOpt = userService.findById(userId);
        if (userOpt.isEmpty()) return null;
        User user = userOpt.get();
        if (!StringUtils.hasText(user.getBangumiAccessToken())) return null;
        return user.getBangumiAccessToken().trim();
    }

    /**
     * 获取番剧对应的 Bangumi subject ID。
     * <p>
     * 优先从本地 Anime 记录读取；本地未记录绑定关系时，回退到弹弹接口的
     * raw JSON（bangumiUrl 字段）解析。getRawJsonByAnimeId 内部同时会
     * 补建/更新本地记录，因此后续请求直接命中数据库。
     */
    private Long getBangumiSubjectId(Long animeId) {
        if (animeId == null) {
            return null;
        }
        Optional<Anime> animeOpt = animeRepository.findByAnimeId(animeId);
        Long subjectId = animeOpt.map(Anime::getBangumiSubjectId).orElse(null);
        if (subjectId != null) {
            return subjectId;
        }
        try {
            String rawJson = animeService.getRawJsonByAnimeId(animeId);
            if (!StringUtils.hasText(rawJson)) {
                return null;
            }
            JsonNode root = objectMapper.readTree(rawJson);
            JsonNode data = root.has("bangumi") ? root.get("bangumi") : root;
            String bangumiUrl = data.has("bangumiUrl") && !data.get("bangumiUrl").isNull()
                    ? data.get("bangumiUrl").asText() : null;
            return extractBangumiSubjectId(bangumiUrl);
        } catch (Exception e) {
            log.warn("Failed to resolve Bangumi subjectId from dandan raw JSON for animeId={}: {}",
                    animeId, e.getMessage());
            return null;
        }
    }

    private static final Pattern BANGUMI_SUBJECT_ID_PATTERN = Pattern.compile("/subject/(\\d+)");

    /**
     * 从 Bangumi URL 中提取 subject ID。
     * 例如: "https://bangumi.tv/subject/571784" → 571784L
     */
    private Long extractBangumiSubjectId(String bangumiUrl) {
        if (bangumiUrl == null || bangumiUrl.isBlank()) {
            return null;
        }
        Matcher matcher = BANGUMI_SUBJECT_ID_PATTERN.matcher(bangumiUrl);
        if (matcher.find()) {
            try {
                return Long.parseLong(matcher.group(1));
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return null;
    }

    /**
     * Resolve the image CDN base URL for the current Bangumi network scheme.
     *
     * <p>Previously this derived the CDN base from the api.bgm.tv mirror config with
     * a hard-coded {@code lain.} assumption. It now delegates to
     * {@link xyz.ezsky.anilink.service.bangumi.BangumiImageUrlService}, which honours an
     * explicitly configured image CDN base first and only then falls back to the
     * {@code api.x -> lain.x} convention.</p>
     */
    private String resolveBangumiImageBase() {
        return bangumiImageUrlService.resolveImageBaseUrl();
    }

    /**
     * 将本地追番状态映射为 Bangumi 收藏类型。
     */
    private Integer mapLocalStatusToBangumiType(String localStatus) {
        if (localStatus == null) return null;
        return switch (localStatus.toLowerCase()) {
            case "wish"     -> BANGUMI_TYPE_WISH;
            case "watched"  -> BANGUMI_TYPE_DONE;
            case "completed"-> BANGUMI_TYPE_DONE;   // 兼容旧值
            case "watching" -> BANGUMI_TYPE_DOING;
            case "on_hold"  -> BANGUMI_TYPE_ON_HOLD;
            case "dropped"  -> BANGUMI_TYPE_DROPPED;
            default -> null;
        };
    }

    /**
     * 批量将条目的所有本篇剧集标记为"看过"。
     */
    private void batchMarkAllEpisodesWatched(String accessToken, Long subjectId) {
        try {
            ResponseEntity<String> response = bangumiApiService.getEpisodes(subjectId, 0, 200, 0);
            if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
                log.warn("Bangumi batch mark: getEpisodes failed for subjectId={}, HTTP {}",
                        subjectId, response.getStatusCode().value());
                return;
            }
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode data = root.get("data");
            if (data == null || !data.isArray() || data.size() == 0) {
                return;
            }

            // 收集所有本篇剧集的 Bangumi episode ID
            var episodeIds = new java.util.ArrayList<Long>();
            for (JsonNode ep : data) {
                long epId = ep.get("id").asLong(-1);
                if (epId > 0) {
                    episodeIds.add(epId);
                }
            }
            if (episodeIds.isEmpty()) return;

            // 批量标记为看过
            String payload = String.format("{\"episode_id\":%s,\"type\":2}",
                    episodeIds.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",", "[", "]")));
            ResponseEntity<String> batchResp = bangumiApiService.patchUserSubjectEpisodeCollection(
                    accessToken, subjectId, payload);
            if (batchResp.getStatusCode().is2xxSuccessful()) {
                log.info("Bangumi batch mark success: subjectId={}, {} episodes marked watched",
                        subjectId, episodeIds.size());
            } else {
                log.warn("Bangumi batch mark failed: subjectId={}, episodes={}, HTTP {}",
                        subjectId, episodeIds.size(), batchResp.getStatusCode().value());
            }
        } catch (Exception e) {
            log.warn("Bangumi batch mark error for subjectId={}: {}", subjectId, e.getMessage());
        }
    }
}
