package xyz.ezsky.anilink.service.autofill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import xyz.ezsky.anilink.service.AnimeService;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 自动补全的目标元数据解析。
 *
 * <p>从弹弹 bangumi 详情中提取目标季的标题/别名、正片列表和关联作品，
 * 并计算前序季累计集数偏移，供多季度候选识别使用。</p>
 */
@Log4j2
@Service
public class AutoFillMetadataService {

    private static final long METADATA_CACHE_MAX_AGE_MINUTES = 30;

    private final AnimeService animeService;
    private final AutoFillCandidateMatcher matcher;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<Long, JsonNode> bangumiCache = new ConcurrentHashMap<>();

    public AutoFillMetadataService(AnimeService animeService, AutoFillCandidateMatcher matcher) {
        this.animeService = animeService;
        this.matcher = matcher;
    }

    public ResolvedTarget resolve(Long animeId, Long bangumiSubjectId, String fallbackTitle) {
        JsonNode bangumi = fetchBangumi(animeId, bangumiSubjectId, fallbackTitle);
        if (bangumi == null) {
            return null;
        }
        Long resolvedAnimeId = longField(bangumi, "animeId");
        if (resolvedAnimeId == null) {
            resolvedAnimeId = animeId;
        }
        String title = textField(bangumi, "animeTitle");
        if (title == null || title.isBlank()) {
            title = fallbackTitle;
        }
        String type = textField(bangumi, "type");
        List<String> aliases = collectAliases(bangumi, title);
        List<AutoFillEpisode> episodes = collectAiredEpisodes(bangumi);
        boolean airing = isAiring(bangumi);
        Integer ordinal = matcher.extractOrdinal(title);
        int offset = 0;
        if (!episodes.isEmpty() && episodes.get(0).rawNumber() > 1) {
            offset = episodes.get(0).rawNumber() - 1;
        } else if (ordinal != null && ordinal > 1) {
            offset = resolveSeasonOffset(resolvedAnimeId, title, aliases, ordinal);
        }
        List<String> siblingTitles = collectSiblingTitles(bangumi, title, aliases);
        AutoFillTargetContext context = matcher.buildContext(
                resolvedAnimeId, title, aliases, ordinal, offset, episodes, type, siblingTitles);
        List<String> queries = buildQueries(title, aliases);
        return new ResolvedTarget(resolvedAnimeId, title, type, aliases, context, queries, airing);
    }

    private JsonNode fetchBangumi(Long animeId, Long bangumiSubjectId, String fallbackTitle) {
        try {
            String raw = null;
            if (animeId != null) {
                raw = animeService.getRawJsonByAnimeIdFresh(animeId, METADATA_CACHE_MAX_AGE_MINUTES);
            }
            if (raw == null && bangumiSubjectId != null) {
                raw = animeService.getRawJsonByBangumiSubjectId(bangumiSubjectId);
            }
            if (raw == null && fallbackTitle != null && !fallbackTitle.isBlank()) {
                String search = animeService.searchDandanAnime(fallbackTitle.trim());
                if (search != null) {
                    JsonNode root = objectMapper.readTree(search);
                    JsonNode animes = root.path("animes");
                    if (animes.isArray()) {
                        for (JsonNode anime : animes) {
                            String candidateTitle = textField(anime, "animeTitle");
                            if (fallbackTitle.equals(candidateTitle)) {
                                Long id = longField(anime, "animeId");
                                if (id != null) {
                                    raw = animeService.getRawJsonByAnimeId(id);
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            if (raw == null || raw.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(raw);
            JsonNode bangumi = root.has("bangumi") ? root.get("bangumi") : root;
            return bangumi == null || bangumi.isMissingNode() || bangumi.isNull() ? null : bangumi;
        } catch (Exception e) {
            log.warn("Failed to resolve auto-fill metadata for animeId={}, subjectId={}: {}",
                    animeId, bangumiSubjectId, e.getMessage());
            return null;
        }
    }

    private List<String> collectAliases(JsonNode bangumi, String title) {
        LinkedHashSet<String> aliases = new LinkedHashSet<>();
        if (title != null && !title.isBlank()) {
            aliases.add(title);
        }
        JsonNode titles = bangumi.path("titles");
        if (titles.isArray()) {
            for (JsonNode item : titles) {
                String t = item.isTextual() ? item.asText() : textField(item, "title");
                if (t != null && !t.isBlank()) {
                    aliases.add(t);
                }
            }
        }
        JsonNode aliasNode = bangumi.path("aliases");
        if (aliasNode.isArray()) {
            for (JsonNode item : aliasNode) {
                String t = item.isTextual() ? item.asText() : textField(item, "title");
                if (t != null && !t.isBlank()) {
                    aliases.add(t);
                }
            }
        }
        return new ArrayList<>(aliases);
    }

    private List<AutoFillEpisode> collectAiredEpisodes(JsonNode bangumi) {
        List<RawEpisode> rawEpisodes = parseRawEpisodes(bangumi);
        if (rawEpisodes.isEmpty()) {
            return List.of();
        }
        // 部分连载番的元数据会提前列出后续集数但 airDate 为空；若整部作品都没有日期则保留全部，
        // 若已有明确日期，则只把最后一个有日期集之后的空日期集视为未播，避免误删历史番剧。
        int lastDatedIndex = -1;
        for (int i = 0; i < rawEpisodes.size(); i++) {
            String airDate = rawEpisodes.get(i).airDate();
            if (airDate != null && airDate.length() >= 10) {
                lastDatedIndex = i;
            }
        }
        LocalDate today = LocalDate.now();
        List<AutoFillEpisode> result = new ArrayList<>();
        int position = 1;
        for (int i = 0; i < rawEpisodes.size(); i++) {
            RawEpisode ep = rawEpisodes.get(i);
            if (ep.date() != null && ep.date().isAfter(today)) {
                continue;
            }
            if (ep.date() == null && lastDatedIndex >= 0 && i > lastDatedIndex) {
                continue;
            }
            result.add(new AutoFillEpisode(ep.episodeId(), ep.rawNumber(), position++, ep.title()));
        }
        return result;
    }

    private List<RawEpisode> parseRawEpisodes(JsonNode bangumi) {
        List<RawEpisode> rawEpisodes = new ArrayList<>();
        JsonNode episodes = bangumi.path("episodes");
        if (!episodes.isArray()) {
            return rawEpisodes;
        }
        for (JsonNode ep : episodes) {
            String number = ep.path("episodeNumber").asText("");
            if (!number.matches("\\d+")) {
                continue;
            }
            int rawNumber;
            try {
                rawNumber = Integer.parseInt(number);
            } catch (NumberFormatException e) {
                continue;
            }
            String episodeId = textField(ep, "episodeId");
            String episodeTitle = textField(ep, "episodeTitle");
            String airDate = textField(ep, "airDate");
            rawEpisodes.add(new RawEpisode(episodeId, rawNumber, episodeTitle, airDate, parseAirDate(airDate)));
        }
        rawEpisodes.sort(Comparator.comparingInt(RawEpisode::rawNumber));
        return rawEpisodes;
    }

    private boolean isAiring(JsonNode bangumi) {
        List<RawEpisode> rawEpisodes = parseRawEpisodes(bangumi);
        if (rawEpisodes.isEmpty()) {
            return false;
        }
        int lastDatedIndex = -1;
        for (int i = 0; i < rawEpisodes.size(); i++) {
            String airDate = rawEpisodes.get(i).airDate();
            if (airDate != null && airDate.length() >= 10) {
                lastDatedIndex = i;
            }
        }
        LocalDate today = LocalDate.now();
        for (int i = 0; i < rawEpisodes.size(); i++) {
            RawEpisode ep = rawEpisodes.get(i);
            if (ep.date() != null && ep.date().isAfter(today)) {
                return true;
            }
            if (ep.date() == null && lastDatedIndex >= 0 && i > lastDatedIndex) {
                return true;
            }
        }
        return false;
    }

    private LocalDate parseAirDate(String airDate) {
        if (airDate == null || airDate.length() < 10) {
            return null;
        }
        try {
            return LocalDate.parse(airDate.substring(0, 10));
        } catch (Exception ignored) {
            // 日期格式异常时按未知处理；有明确日期的集数范围之后的空日期仍会被视为未播。
            return null;
        }
    }

    /**
     * 递归遍历关联作品，累加目标季之前各季的正片数量。
     * 仅在能从关联图找到前序作品时返回正偏移；找不到时返回 0，候选匹配会退化为按集数范围判断。
     */
    private int resolveSeasonOffset(Long targetAnimeId, String targetTitle, List<String> targetAliases, int targetOrdinal) {
        JsonNode target = targetAnimeId == null ? null : fetchBangumiNode(targetAnimeId);
        if (target == null) {
            return 0;
        }
        String targetBase = matcher.normalize(matcher.stripTitle(targetTitle));
        Set<Long> visited = new HashSet<>();
        Set<Long> predecessorIds = new LinkedHashSet<>();
        ArrayDeque<Long> queue = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        if (targetAnimeId != null) {
            visited.add(targetAnimeId);
        }
        addRelatedIds(target, queue, depths, 0);
        while (!queue.isEmpty() && visited.size() < 40) {
            Long id = queue.poll();
            Integer depthValue = depths.poll();
            int depth = depthValue == null ? 0 : depthValue;
            if (id == null || !visited.add(id)) {
                continue;
            }
            JsonNode related = fetchBangumiNode(id);
            if (related == null) {
                continue;
            }
            String relatedTitle = textField(related, "animeTitle");
            String type = textField(related, "type");
            List<String> relatedAliases = collectAliases(related, relatedTitle);
            Integer relatedOrdinal = matcher.extractOrdinal(relatedTitle);
            if (relatedOrdinal == null) {
                for (String alias : relatedAliases) {
                    relatedOrdinal = matcher.extractOrdinal(alias);
                    if (relatedOrdinal != null) break;
                }
            }
            List<AutoFillEpisode> relatedEpisodes = collectAiredEpisodes(related);
            boolean tvLike = type == null || !type.toLowerCase().contains("movie") && !type.toLowerCase().contains("ova");
            boolean specialTitle = relatedTitle != null && relatedTitle.matches("(?i).*(OVA|剧场版|劇場版|总集篇|總集篇|特别|特別|Recap|Redial).*");
            boolean sameBase = relatedTitle != null && targetBase.length() >= 3
                    && matcher.normalize(matcher.stripTitle(relatedTitle)).contains(targetBase);
            boolean isPredecessor = relatedOrdinal != null && relatedOrdinal < targetOrdinal
                    || (relatedOrdinal == null && sameBase);
            if (tvLike && !specialTitle && isPredecessor && relatedEpisodes.size() >= 3) {
                predecessorIds.add(id);
            }
            if (depth < 3) {
                addRelatedIds(related, queue, depths, depth + 1);
            }
        }
        int total = 0;
        for (Long id : predecessorIds) {
            JsonNode related = fetchBangumiNode(id);
            if (related != null) {
                total += collectAiredEpisodes(related).size();
            }
        }
        return total;
    }

    private void addRelatedIds(JsonNode bangumi, ArrayDeque<Long> queue, ArrayDeque<Integer> depths, int depth) {
        JsonNode relateds = bangumi.path("relateds");
        if (!relateds.isArray()) {
            return;
        }
        for (JsonNode related : relateds) {
            Long id = longField(related, "animeId");
            if (id != null) {
                queue.add(id);
                depths.add(depth);
            }
        }
    }

    private JsonNode fetchBangumiNode(Long animeId) {
        if (animeId == null) {
            return null;
        }
        JsonNode cached = bangumiCache.get(animeId);
        if (cached != null) {
            return cached;
        }
        try {
            String raw = animeService.getRawJsonByAnimeId(animeId);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(raw);
            JsonNode bangumi = root.has("bangumi") ? root.get("bangumi") : root;
            if (bangumi != null && !bangumi.isNull()) {
                bangumiCache.put(animeId, bangumi);
                return bangumi;
            }
        } catch (Exception e) {
            log.debug("Failed to load related anime {}: {}", animeId, e.getMessage());
        }
        return null;
    }

    private List<String> collectSiblingTitles(JsonNode bangumi, String targetTitle, List<String> aliases) {
        List<String> bases = new ArrayList<>();
        for (String t : concat(targetTitle, aliases)) {
            String base = matcher.normalize(matcher.stripTitle(t));
            if (base.length() >= 3 && !bases.contains(base)) {
                bases.add(base);
            }
        }
        List<String> siblings = new ArrayList<>();
        JsonNode relateds = bangumi.path("relateds");
        if (!relateds.isArray()) {
            return siblings;
        }
        for (JsonNode related : relateds) {
            String t = textField(related, "animeTitle");
            if (t == null || t.isBlank()) {
                continue;
            }
            AutoFillCandidateMatcher.SeasonInfo seasonInfo = matcher.extractSeasons(t);
            if (!seasonInfo.strong.isEmpty() || !seasonInfo.code.isEmpty() || !seasonInfo.ranges.isEmpty()) {
                continue;
            }
            String base = matcher.normalize(matcher.stripTitle(t));
            if (base.length() >= 4 && bases.stream().noneMatch(b -> b.contains(base)) && !siblings.contains(t)) {
                siblings.add(t);
            }
        }
        return siblings;
    }

    private List<String> concat(String first, List<String> rest) {
        List<String> all = new ArrayList<>();
        if (first != null) all.add(first);
        if (rest != null) all.addAll(rest);
        return all;
    }

    private List<String> buildQueries(String title, List<String> aliases) {
        LinkedHashSet<String> queries = new LinkedHashSet<>();
        addQuery(queries, title);
        addQuery(queries, matcher.stripTitle(title));
        for (String alias : aliases) {
            if (queries.size() >= 4) break;
            String base = matcher.stripTitle(alias);
            if (base != null && base.length() >= 2 && !base.equals(title)) {
                addQuery(queries, base);
            }
        }
        for (String alias : aliases) {
            if (queries.size() >= 4) break;
            addQuery(queries, alias);
        }
        return new ArrayList<>(queries);
    }

    private void addQuery(Set<String> queries, String value) {
        if (value == null) return;
        String q = value.trim();
        if (q.length() >= 2 && q.length() <= 200) {
            queries.add(q);
        }
    }

    private String textField(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText(null);
        return text == null || text.isBlank() ? null : text;
    }

    private Long longField(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return value.isNumber() ? value.asLong() : Long.parseLong(value.asText());
        } catch (Exception e) {
            return null;
        }
    }

    public record ResolvedTarget(
            Long animeId,
            String animeTitle,
            String type,
            List<String> aliases,
            AutoFillTargetContext context,
            List<String> queries,
            boolean airing
    ) {
        public ResolvedTarget(
                Long animeId,
                String animeTitle,
                String type,
                List<String> aliases,
                AutoFillTargetContext context,
                List<String> queries
        ) {
            this(animeId, animeTitle, type, aliases, context, queries, false);
        }
    }

    private record RawEpisode(
            String episodeId,
            int rawNumber,
            String title,
            String airDate,
            LocalDate date
    ) {
    }
}
