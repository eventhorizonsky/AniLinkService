package xyz.ezsky.anilink.service.autofill;

import org.springframework.stereotype.Component;
import xyz.ezsky.anilink.model.vo.ResourceSearchVO;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自动补全的候选标题解析与匹配。
 *
 * <p>只使用确定性的规则：季度/篇章身份、累计集号、分辨率、字幕语言/内外挂和字幕组偏好。
 * 不接入 LLM。标题只是初筛证据，下载后的弹弹匹配结果仍是最终确认依据。</p>
 */
@Component
public class AutoFillCandidateMatcher {

    private static final String T2S_PAIRS =
            "與与 馳驰 於于 談谈 戀恋 愛爱 見见 這这 場场 為为 個个 們们 時时 間间 無无 職职 轉转 "
                    + "開开 從从 來来 對对 說说 過过 還还 進进 後后 續续 編编 導导 觀观 聽听 聲声 畫画 繪绘 "
                    + "盡尽 頭头 種种 樣样 線线 級级 終终 結结 動动 國国 際际 異异 變变 換换 讓让 嗎吗 麼么 "
                    + "裡里 裏里 週周 邊边 體体 簡简 雙双 語语 內内 掛挂 質质 碼码 當当 膽胆 黨党 義义 輝辉 "
                    + "耀耀 遊游 滅灭 車车 記记 聞闻 問问 題题 發发 現现 實实 樂乐 園园 風风 雲云 電电 視视 "
                    + "網网 絡络 點点 擊击 載载 連连 書书 冊册 圖图 劇剧 灣湾 臺台 萬万 億亿 歲岁 兒儿 兩两 "
                    + "隻只 條条 張张 號号 稱称 謂谓 應应 該该 傳传 候候 氣气 進进 來来 這麼么";

    private static final char[] T2S_SOURCE;
    private static final char[] T2S_TARGET;

    static {
        String[] pairs = T2S_PAIRS.split("\\s+");
        List<Character> from = new ArrayList<>();
        List<Character> to = new ArrayList<>();
        for (String pair : pairs) {
            if (pair.length() == 2) {
                from.add(pair.charAt(0));
                to.add(pair.charAt(1));
            }
        }
        T2S_SOURCE = new char[from.size()];
        T2S_TARGET = new char[to.size()];
        for (int i = 0; i < from.size(); i++) {
            T2S_SOURCE[i] = from.get(i);
            T2S_TARGET[i] = to.get(i);
        }
    }

    private static final Pattern YEAR_SUFFIX = Pattern.compile("[（(]\\s*(19|20)\\d{2}\\s*[)）]\\s*$");
    private static final Pattern SXXEYY = Pattern.compile("(?i)(?<![a-z])s\\s*\\d{1,2}\\s*e\\s*(\\d{1,3})(?:\\s*[-~～]\\s*e?\\s*(\\d{1,3}))?");
    private static final Pattern SXX = Pattern.compile("(?i)(?<![a-z])s\\s*0?(\\d{1,2})(?!\\d)");
    private static final Pattern SEASON_WORD = Pattern.compile("(?i)season\\s*0?(\\d{1,2})(?!\\d)(?!\\s*-?\\s*(?:bit|bits|fps|hz|k\\b|p\\b))");
    private static final Pattern NTH_SEASON = Pattern.compile("(?i)(\\d{1,2})(?:st|nd|rd|th)\\s*season");
    private static final Pattern CN_SEASON = Pattern.compile("第\\s*([一二两三四五六七八九十\\d]+)\\s*[季期]");
    private static final Pattern ALL_SEASONS = Pattern.compile("全\\s*([一二两三四五六七八九十\\d]+)\\s*季");
    private static final Pattern SEASON_RANGE = Pattern.compile("(\\d{1,2})\\s*[-~～至]\\s*(\\d{1,2})\\s*季");

    private static final Pattern RES_2160 = Pattern.compile("(?i)(2160p|4k|3840\\s*[x×]\\s*2160|uhd)");
    private static final Pattern RES_1080 = Pattern.compile("(?i)(1080p|1920\\s*[x×]\\s*1080|fhd)");
    private static final Pattern RES_720 = Pattern.compile("(?i)(720p|1280\\s*[x×]\\s*720)");
    private static final Pattern RES_480 = Pattern.compile("(?i)480p");
    private static final Pattern RES_1440 = Pattern.compile("(?i)1440p");
    private static final Pattern FILE_SIZE = Pattern.compile("(?i)([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|GiB|MB|MiB|KB|KiB|B)\\b");

    private static final Pattern SIMPLIFIED = Pattern.compile("(?i)(简体|簡體|简中|簡中|chs|简日|簡日|简繁|簡繁|官方简繁|官方簡繁|简体双语|繁體雙語)");
    private static final Pattern TRADITIONAL = Pattern.compile("(?i)(繁体|繁體|繁中|繁中|cht|big5|繁日|簡繁|简繁|官方简繁|官方簡繁)");
    private static final Pattern GB_TOKEN = Pattern.compile("(?i)(?<![a-z])gb(?![a-z])");

    private static final Pattern BRACKET_RANGE = Pattern.compile("[\\[【(]\\s*(\\d{1,3})\\s*[-~～至]\\s*(\\d{1,3})(?:\\s*\\([^)]*\\))?\\s*[\\]】)]");
    private static final Pattern CN_RANGE = Pattern.compile("第\\s*(\\d{1,3})\\s*[-~～至]\\s*(\\d{1,3})\\s*[话話集]");
    private static final Pattern TV_RANGE = Pattern.compile("(?<![\\dA-Za-z])(\\d{1,3})\\s*[-~～至]\\s*(\\d{1,3})\\s*(?:TV|全集|全|集)");
    private static final Pattern BARE_RANGE = Pattern.compile("(?i)(?:\\||\\s)(\\d{1,3})\\s*[-~～至]\\s*(\\d{1,3})(?=\\s|\\[|\\]|$)");
    private static final Pattern LOOSE_RANGE = Pattern.compile("(?i)(?<![\\dA-Za-z])(\\d{1,3})\\s*[-~～至]\\s*(\\d{1,3})(?=\\s*(?:\\+|Fin\\b|END\\b|全集|全|TV|\\[|\\]|\\)|$))");
    private static final Pattern EPISODE_BEFORE_BRACKET = Pattern.compile("(?i)(?<![\\dA-Za-z])(0[1-9]|[1-9]\\d)(?=\\s*[\\[【][^\\]】]*(?:BD|BDRip|WEB|1080|720|HEVC|AVC|AV1|简|繁|字幕|Fin|全集))");
    private static final Pattern BRACKET_SINGLE = Pattern.compile("[\\[【]\\s*(\\d{1,3})\\s*[\\]】]");
    private static final Pattern CN_SINGLE = Pattern.compile("第\\s*(\\d{1,3})\\s*[话話集]");
    private static final Pattern DASH_SINGLE = Pattern.compile("\\s[-–—]\\s*(\\d{1,3})\\s*(?=[\\[(（])");
    private static final Pattern FIRST_LEADING_BRACKET_GROUP = Pattern.compile("^\\s*[\\[【(][^\\]】)]*[\\]】)]\\s*");

    private static final Pattern NON_VIDEO = Pattern.compile("(?i)(原声带|原聲帶|サウンドトラック|soundtrack|音乐会|音樂會|concert|主题曲|主題曲|广播剧|廣播劇|dramacd|音乐合集)");
    private static final Pattern MOVIE = Pattern.compile("(?i)(剧场版|劇場版|电影版|電影版|the\\s*movie|movie)");
    private static final Pattern EXTENDED = Pattern.compile("(?i)(加长版|加長版|extend\\s*ver)");
    private static final Pattern SPECIAL = Pattern.compile("(?i)(ova|特别编集版|特別編集版|总集篇|總集篇|recap|redial)");
    private static final Pattern FULL_MARK = Pattern.compile("(?i)(\\[Fin\\]|全集|合集|complete|完结|完結)");

    private static final Set<String> ROMAN = Set.of("Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ");

    public AutoFillTargetContext buildContext(Long animeId, String animeTitle, List<String> aliases, Integer ordinal,
                                               int absoluteOffset, List<AutoFillEpisode> episodes, String type,
                                               List<String> siblingTitles) {
        List<String> cleanAliases = new ArrayList<>();
        if (animeTitle != null && !animeTitle.isBlank()) {
            cleanAliases.add(animeTitle);
        }
        if (aliases != null) {
            for (String alias : aliases) {
                if (alias != null && !alias.isBlank() && !cleanAliases.contains(alias)) {
                    cleanAliases.add(alias);
                }
            }
        }
        LinkedHashSet<String> bases = new LinkedHashSet<>();
        for (String alias : cleanAliases) {
            String base = normalize(stripTitle(alias));
            if (base.length() >= 3) {
                bases.add(base);
            }
        }
        return new AutoFillTargetContext(animeId, animeTitle, cleanAliases, new ArrayList<>(bases),
                ordinal, absoluteOffset, episodes, type, siblingTitles == null ? List.of() : siblingTitles);
    }

    public Integer extractOrdinal(String title) {
        SeasonInfo info = extractSeasons(title);
        if (info.ranges.isEmpty() && info.strong.size() == 1) {
            return info.strong.iterator().next();
        }
        if (info.ranges.isEmpty() && info.strong.isEmpty() && info.code.size() == 1) {
            return info.code.iterator().next();
        }
        return null;
    }

    public AutoFillMatchDecision match(AutoFillTargetContext ctx, ResourceSearchVO.ResourceItem item, AutoFillPreferences prefs) {
        if (item == null) {
            return AutoFillMatchDecision.reject("empty_candidate");
        }
        String title = item.getTitle() == null ? "" : item.getTitle();
        String normalizedTitle = normalize(title);

        if (NON_VIDEO.matcher(title).find()) {
            return AutoFillMatchDecision.reject("non_video");
        }
        String type = ctx.type() == null ? "" : ctx.type().toLowerCase(Locale.ROOT);
        boolean isTvTarget = type.contains("tvseries") || type.equals("tv") || type.contains("tvseries");
        if (isTvTarget && (MOVIE.matcher(title).find() || EXTENDED.matcher(title).find())) {
            return AutoFillMatchDecision.reject("movie_or_extended_for_non_movie_target");
        }
        if (isTvTarget && SPECIAL.matcher(title).find()
                && !Pattern.compile("(?i)(TV|全集|合集|\\d{1,3}\\s*[-~]\\s*\\d{1,3})").matcher(title).find()) {
            return AutoFillMatchDecision.reject("standalone_special_for_tv_target");
        }
        for (String sibling : ctx.siblingTitles()) {
            String s = normalize(sibling);
            if (s.length() >= 4 && normalizedTitle.contains(s)) {
                return AutoFillMatchDecision.reject("sibling_title_matched");
            }
        }
        String normalizedAfterFirstGroup = normalize(stripFirstLeadingBracketGroup(title));
        boolean baseMatched = ctx.bases().stream().anyMatch(b -> b.length() >= 3
                && matchesBase(normalizedTitle, normalizedAfterFirstGroup, b));
        if (!baseMatched) {
            return AutoFillMatchDecision.reject("base_title_not_matched");
        }

        SeasonInfo seasonInfo = extractSeasons(title);
        // SxxEyy 中的 Sxx 只作为弱证据：第三季资源可能沿用全系列累计编号 S01E36。
        // 明确的季度短语（第N季 / Season N / S03）优先；只有没有强证据时才用 Sxx 编码判断。
        Set<Integer> seasons = seasonInfo.strong;
        Integer targetOrdinal = ctx.ordinal();
        boolean multiSeasonPack = false;
        if (!seasonInfo.ranges.isEmpty()) {
            boolean containsTarget = false;
            for (int[] range : seasonInfo.ranges) {
                int from = Math.min(range[0], range[1]);
                int to = Math.max(range[0], range[1]);
                int wanted = targetOrdinal == null ? 1 : targetOrdinal;
                if (wanted >= from && wanted <= to) {
                    containsTarget = true;
                }
            }
            if (!containsTarget) {
                return AutoFillMatchDecision.reject("multi_season_pack_without_target");
            }
            multiSeasonPack = true;
        }
        if (!seasons.isEmpty()) {
            if (targetOrdinal != null) {
                if (seasons.size() > 1 && seasons.contains(targetOrdinal)) {
                    multiSeasonPack = true;
                } else if (!seasons.equals(Set.of(targetOrdinal))) {
                    return AutoFillMatchDecision.reject("season_mismatch:" + seasons + "!=" + targetOrdinal);
                }
            } else if (seasons.size() > 1 && seasons.contains(1)) {
                multiSeasonPack = true;
            } else if (seasons.stream().anyMatch(s -> s > 1)) {
                return AutoFillMatchDecision.reject("season_marker_but_target_ambiguous:" + seasons);
            }
        } else if (!seasonInfo.code.isEmpty()) {
            if (targetOrdinal == null) {
                if (seasonInfo.code.stream().anyMatch(s -> s > 1)) {
                    return AutoFillMatchDecision.reject("season_code_but_target_ambiguous:" + seasonInfo.code);
                }
            } else if (!seasonInfo.code.contains(targetOrdinal)) {
                return AutoFillMatchDecision.reject("sequel_without_season_marker");
            }
        } else if (targetOrdinal != null && targetOrdinal > 1) {
            if (!hasTargetCumulativeEpisodeEvidence(ctx, title)) {
                return AutoFillMatchDecision.reject("sequel_without_season_marker");
            }
        }
        if (multiSeasonPack && !prefs.allowMultiSeasonPack()) {
            return AutoFillMatchDecision.reject("multi_season_pack");
        }

        int resolution = detectResolution(title);
        if (resolution == 0) {
            return AutoFillMatchDecision.reject("unknown_resolution");
        }
        if (resolution < prefs.minResolution()) {
            return AutoFillMatchDecision.reject("below_min_resolution:" + resolution);
        }
        long fileSizeBytes = parseFileSizeBytes(item.getFileSize());
        if (prefs.maxDownloadSizeGb() > 0 && fileSizeBytes > 0
                && fileSizeBytes > (long) (prefs.maxDownloadSizeGb() * 1024L * 1024L * 1024L)) {
            return AutoFillMatchDecision.reject("exceeds_max_size:" + item.getFileSize());
        }
        Set<String> languages = detectLanguages(title);
        if (languages.isEmpty()) {
            return AutoFillMatchDecision.reject("no_chinese_subtitle_evidence");
        }
        if (prefs.subtitleLanguages() == null || prefs.subtitleLanguages().isEmpty()
                || languages.stream().noneMatch(prefs.subtitleLanguages()::contains)) {
            return AutoFillMatchDecision.reject("subtitle_language_not_accepted:" + languages);
        }
        Set<String> modes = detectModes(title);
        if (prefs.subtitleModes() == null || prefs.subtitleModes().isEmpty()
                || modes.stream().noneMatch(prefs.subtitleModes()::contains)) {
            return AutoFillMatchDecision.reject("subtitle_mode_not_accepted:" + modes);
        }
        String subgroup = item.getSubgroupName() == null ? "" : item.getSubgroupName();
        if (prefs.excludedSubgroups() != null) {
            for (String excluded : prefs.excludedSubgroups()) {
                if (excluded != null && !excluded.isBlank()
                        && subgroup.toLowerCase(Locale.ROOT).contains(excluded.toLowerCase(Locale.ROOT))) {
                    return AutoFillMatchDecision.reject("excluded_subgroup:" + excluded);
                }
            }
        }

        List<Integer> planned = planEpisodes(ctx, title, seasonInfo, multiSeasonPack);
        if (planned.isEmpty()) {
            return AutoFillMatchDecision.reject("episodes_not_in_target");
        }
        boolean fullSeason = planned.size() >= ctx.episodes().size() && ctx.episodes().size() > 0;
        int score = 100;
        if (targetOrdinal != null && !seasonInfo.strong.isEmpty()) {
            score += 20;
        }
        if (fullSeason) {
            score += 100;
        }
        score += planned.size() * 10;
        score += resolution / 10;
        if (prefs.preferredSubgroups() != null) {
            for (int i = 0; i < prefs.preferredSubgroups().size(); i++) {
                String preferred = prefs.preferredSubgroups().get(i);
                if (preferred != null && !preferred.isBlank()
                        && subgroup.toLowerCase(Locale.ROOT).contains(preferred.toLowerCase(Locale.ROOT))) {
                    score += 60 - Math.min(i, 10) * 4;
                    break;
                }
            }
        }
        if (languages.contains("zh-Hans") && languages.contains("zh-Hant")) {
            score += 8;
        }
        if (modes.contains("external") && prefs.subtitleModes().contains("external")) {
            score += 3;
        }
        if (modes.contains("embedded") && prefs.subtitleModes().contains("embedded")) {
            score += 3;
        }
        return new AutoFillMatchDecision(true, score, "matched", resolution, languages, modes,
                planned, fullSeason);
    }

    /**
     * 按得分从高到低排序，得分相同则优先覆盖集数更多、分辨率更高的候选。
     */
    public Comparator<ResourceSearchVO.ResourceItem> candidateOrder(AutoFillTargetContext ctx, AutoFillPreferences prefs) {
        return (a, b) -> {
            AutoFillMatchDecision ma = match(ctx, a, prefs);
            AutoFillMatchDecision mb = match(ctx, b, prefs);
            int c = Integer.compare(mb.score(), ma.score());
            if (c != 0) {
                return c;
            }
            c = Integer.compare(mb.plannedPositions().size(), ma.plannedPositions().size());
            if (c != 0) {
                return c;
            }
            c = Integer.compare(mb.resolution(), ma.resolution());
            if (c != 0) {
                return c;
            }
            String da = a.getPublishDate() == null ? "" : a.getPublishDate();
            String db = b.getPublishDate() == null ? "" : b.getPublishDate();
            return db.compareTo(da);
        };
    }

    private List<Integer> planEpisodes(AutoFillTargetContext ctx, String title, SeasonInfo seasonInfo, boolean multiSeasonPack) {
        List<AutoFillEpisode> episodes = ctx.episodes();
        int n = episodes.size();
        if (n == 0) {
            return List.of();
        }
        Set<Integer> numbers = extractEpisodeNumbers(title);
        boolean fullMark = FULL_MARK.matcher(title).find();
        if (numbers.isEmpty() && (fullMark || n == 1 || multiSeasonPack)) {
            List<Integer> all = new ArrayList<>();
            for (int i = 1; i <= n; i++) {
                all.add(i);
            }
            return all;
        }
        if (numbers.isEmpty()) {
            return List.of();
        }
        TreeSet<Integer> rawNumbers = new TreeSet<>();
        for (AutoFillEpisode episode : episodes) {
            rawNumbers.add(episode.rawNumber());
        }
        LinkedHashSet<Integer> positions = new LinkedHashSet<>();
        boolean allInRaw = numbers.stream().allMatch(rawNumbers::contains);
        boolean allInRelative = numbers.stream().allMatch(v -> v >= 1 && v <= n);
        boolean allInOffset = ctx.absoluteOffset() > 0 && numbers.stream().allMatch(v -> v > ctx.absoluteOffset() && v <= ctx.absoluteOffset() + n);
        if (allInRaw) {
            for (int value : numbers) {
                for (AutoFillEpisode episode : episodes) {
                    if (episode.rawNumber() == value) {
                        positions.add(episode.position());
                    }
                }
            }
        } else if (allInRelative) {
            positions.addAll(numbers);
        } else if (allInOffset) {
            for (int value : numbers) {
                positions.add(value - ctx.absoluteOffset());
            }
        } else if (numbers.size() == n && isConsecutive(numbers)) {
            for (int i = 1; i <= n; i++) {
                positions.add(i);
            }
        } else {
            // 明确标记了目标季度、但集号超出可推断范围时，不做猜测，交给下一个候选。
            return List.of();
        }
        positions.removeIf(p -> p < 1 || p > n);
        return new ArrayList<>(positions);
    }

    private boolean isConsecutive(Set<Integer> values) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int v : values) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        return max - min + 1 == values.size();
    }

    public Set<Integer> extractEpisodeNumbers(String title) {
        String t = title == null ? "" : title;
        TreeSet<Integer> numbers = new TreeSet<>();
        Matcher m = SXXEYY.matcher(t);
        while (m.find()) {
            int a = parseInt(m.group(1));
            int b = m.group(2) == null ? a : parseInt(m.group(2));
            addRange(numbers, a, b);
        }
        m = BRACKET_RANGE.matcher(t);
        while (m.find()) {
            addRange(numbers, parseInt(m.group(1)), parseInt(m.group(2)));
        }
        m = CN_RANGE.matcher(t);
        while (m.find()) {
            addRange(numbers, parseInt(m.group(1)), parseInt(m.group(2)));
        }
        m = TV_RANGE.matcher(t);
        while (m.find()) {
            addRange(numbers, parseInt(m.group(1)), parseInt(m.group(2)));
        }
        m = BARE_RANGE.matcher(t);
        while (m.find()) {
            addRange(numbers, parseInt(m.group(1)), parseInt(m.group(2)));
        }
        m = LOOSE_RANGE.matcher(t);
        while (m.find()) {
            addRange(numbers, parseInt(m.group(1)), parseInt(m.group(2)));
        }
        m = EPISODE_BEFORE_BRACKET.matcher(t);
        while (m.find()) {
            int v = parseInt(m.group(1));
            if (v > 0 && v <= 999) {
                numbers.add(v);
            }
        }
        m = BRACKET_SINGLE.matcher(t);
        while (m.find()) {
            int v = parseInt(m.group(1));
            if (v > 0 && v <= 999) {
                numbers.add(v);
            }
        }
        m = CN_SINGLE.matcher(t);
        while (m.find()) {
            int v = parseInt(m.group(1));
            if (v > 0 && v <= 999) {
                numbers.add(v);
            }
        }
        m = DASH_SINGLE.matcher(t);
        while (m.find()) {
            int v = parseInt(m.group(1));
            if (v > 0 && v <= 999) {
                numbers.add(v);
            }
        }
        return numbers;
    }

    private void addRange(Set<Integer> target, int a, int b) {
        if (a <= 0 || b < a || b > 999 || b - a > 500) {
            return;
        }
        for (int i = a; i <= b; i++) {
            target.add(i);
        }
    }

    private int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return -1;
        }
    }

    private boolean hasTargetCumulativeEpisodeEvidence(AutoFillTargetContext ctx, String title) {
        Set<Integer> numbers = extractEpisodeNumbers(title);
        if (numbers.isEmpty()) {
            return false;
        }
        int count = ctx.episodes().size();
        Set<Integer> rawNumbers = ctx.episodes().stream()
                .map(AutoFillEpisode::rawNumber)
                .collect(java.util.stream.Collectors.toSet());
        boolean allInRaw = numbers.stream().allMatch(rawNumbers::contains);
        boolean allInOffset = ctx.absoluteOffset() > 0
                && numbers.stream().allMatch(v -> v > ctx.absoluteOffset() && v <= ctx.absoluteOffset() + count);
        boolean hasCumulativeNumber = numbers.stream().anyMatch(v -> v > count);
        return hasCumulativeNumber && (allInRaw || allInOffset);
    }

    private boolean matchesBase(String normalizedTitle, String normalizedAfterFirstGroup, String base) {
        boolean latin = base.chars().anyMatch(c -> c >= 'a' && c <= 'z');
        if (!latin) {
            return normalizedTitle.contains(base);
        }
        return containsLatinBaseAtBoundary(normalizedTitle, base)
                || containsLatinBaseAtBoundary(normalizedAfterFirstGroup, base);
    }

    private boolean containsLatinBaseAtBoundary(String normalizedTitle, String base) {
        int from = 0;
        while (from < normalizedTitle.length()) {
            int idx = normalizedTitle.indexOf(base, from);
            if (idx < 0) {
                return false;
            }
            if (idx == 0) {
                return true;
            }
            char prev = normalizedTitle.charAt(idx - 1);
            if (prev < 'a' || prev > 'z') {
                return true;
            }
            from = idx + 1;
        }
        return false;
    }

    private String stripFirstLeadingBracketGroup(String title) {
        if (title == null) {
            return "";
        }
        return FIRST_LEADING_BRACKET_GROUP.matcher(title).replaceFirst("");
    }

    public int detectResolution(String title) {
        String t = title == null ? "" : title;
        if (RES_2160.matcher(t).find()) return 2160;
        if (RES_1440.matcher(t).find()) return 1440;
        if (RES_1080.matcher(t).find()) return 1080;
        if (RES_720.matcher(t).find()) return 720;
        if (RES_480.matcher(t).find()) return 480;
        return 0;
    }

    private long parseFileSizeBytes(String fileSize) {
        if (fileSize == null || fileSize.isBlank()) {
            return 0;
        }
        String text = fileSize.trim();
        if (text.matches("\\d+")) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        Matcher m = FILE_SIZE.matcher(text);
        if (!m.find()) {
            return 0;
        }
        double value;
        try {
            value = Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
        String unit = m.group(2).toUpperCase(Locale.ROOT);
        double multiplier = switch (unit) {
            case "TB" -> 1024d * 1024 * 1024 * 1024;
            case "GB", "GIB" -> 1024d * 1024 * 1024;
            case "MB", "MIB" -> 1024d * 1024;
            case "KB", "KIB" -> 1024d;
            default -> 1d;
        };
        return (long) (value * multiplier);
    }

    public Set<String> detectLanguages(String title) {
        String t = title == null ? "" : title;
        LinkedHashSet<String> langs = new LinkedHashSet<>();
        if (SIMPLIFIED.matcher(t).find() || GB_TOKEN.matcher(t).find()) {
            langs.add("zh-Hans");
        }
        if (TRADITIONAL.matcher(t).find()) {
            langs.add("zh-Hant");
        }
        return langs;
    }

    public Set<String> detectModes(String title) {
        String t = title == null ? "" : title;
        LinkedHashSet<String> modes = new LinkedHashSet<>();
        if (Pattern.compile("(?i)(外挂|外掛)").matcher(t).find()) {
            modes.add("external");
        }
        if (Pattern.compile("(?i)(内封|內封|内嵌|內嵌|硬字幕)").matcher(t).find()) {
            modes.add("embedded");
        }
        if (modes.isEmpty()) {
            modes.add("unknown");
        }
        return modes;
    }

    public SeasonInfo extractSeasons(String title) {
        String t = title == null ? "" : title;
        LinkedHashSet<Integer> strong = new LinkedHashSet<>();
        LinkedHashSet<Integer> code = new LinkedHashSet<>();
        List<int[]> ranges = new ArrayList<>();

        Matcher m = CN_SEASON.matcher(t);
        while (m.find()) {
            Integer v = cnToInt(m.group(1));
            if (v != null) {
                strong.add(v);
            }
        }
        m = SXXEYY.matcher(t);
        while (m.find()) {
            // SxxEyy 是集号编码，不直接当作季度身份；仅保留为累计编号线索。
            Matcher s = SXX.matcher(m.group());
            if (s.find()) {
                Integer v = parseIntOrNull(s.group(1));
                if (v != null) {
                    code.add(v);
                }
            }
        }
        m = SXX.matcher(t);
        while (m.find()) {
            int end = m.end();
            String rest = t.substring(end);
            if (rest.matches("(?is)^\\s*e\\s*\\d.*")) {
                continue;
            }
            Integer v = parseIntOrNull(m.group(1));
            if (v != null) {
                strong.add(v);
            }
        }
        m = SEASON_WORD.matcher(t);
        while (m.find()) {
            Integer v = parseIntOrNull(m.group(1));
            if (v != null) {
                strong.add(v);
            }
        }
        m = NTH_SEASON.matcher(t);
        while (m.find()) {
            Integer v = parseIntOrNull(m.group(1));
            if (v != null) {
                strong.add(v);
            }
        }
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            String s = String.valueOf(c);
            if (ROMAN.contains(s)) {
                strong.add(switch (c) {
                    case 'Ⅱ' -> 2;
                    case 'Ⅲ' -> 3;
                    case 'Ⅳ' -> 4;
                    default -> 5;
                });
            }
        }
        m = ALL_SEASONS.matcher(t);
        while (m.find()) {
            Integer v = cnToInt(m.group(1));
            if (v != null && v >= 1) {
                ranges.add(new int[]{1, v});
                for (int i = 1; i <= v; i++) {
                    strong.add(i);
                }
            }
        }
        m = SEASON_RANGE.matcher(t);
        while (m.find()) {
            Integer a = parseIntOrNull(m.group(1));
            Integer b = parseIntOrNull(m.group(2));
            if (a != null && b != null && b > a) {
                ranges.add(new int[]{a, b});
                for (int i = a; i <= b; i++) {
                    strong.add(i);
                }
            }
        }
        return new SeasonInfo(strong, code, ranges);
    }

    private Integer parseIntOrNull(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return null;
        }
    }

    private Integer cnToInt(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.matches("\\d+")) {
            return Integer.parseInt(s);
        }
        Map<Character, Integer> digits = Map.ofEntries(
                Map.entry('零', 0), Map.entry('一', 1), Map.entry('二', 2), Map.entry('两', 2),
                Map.entry('三', 3), Map.entry('四', 4), Map.entry('五', 5), Map.entry('六', 6),
                Map.entry('七', 7), Map.entry('八', 8), Map.entry('九', 9));
        if (s.length() == 1) {
            return digits.get(s.charAt(0));
        }
        if (s.contains("十")) {
            String[] parts = s.split("十", -1);
            Integer tensDigit = parts[0].isEmpty() ? 1 : digits.get(parts[0].charAt(0));
            Integer onesDigit = parts.length < 2 || parts[1].isEmpty() ? 0 : digits.get(parts[1].charAt(0));
            if (tensDigit == null || onesDigit == null) {
                return null;
            }
            int tens = tensDigit;
            int ones = onesDigit;
            return tens * 10 + ones;
        }
        return null;
    }

    public String stripTitle(String title) {
        if (title == null) {
            return "";
        }
        String s = YEAR_SUFFIX.matcher(title.trim()).replaceFirst("").trim();
        Pattern[] patterns = {
                Pattern.compile("第\\s*[一二两三四五六七八九十\\d]+\\s*[季期]\\s*$"),
                Pattern.compile("(?i)season\\s*\\d+\\s*$"),
                Pattern.compile("(?i)(?<![a-z])s\\s*0?\\d{1,2}\\s*$"),
                Pattern.compile("(?i)\\d{1,2}(?:st|nd|rd|th)\\s*season\\s*$"),
                Pattern.compile("[ⅡⅢⅣⅤ]\\s*$"),
                Pattern.compile("(?i)part\\s*\\d+\\s*$"),
                Pattern.compile("(前篇|后篇|後篇|上半|下半|前半|后半|後半)\\s*$"),
                Pattern.compile("[～~]\\s*.*$")
        };
        for (int round = 0; round < 3; round++) {
            String old = s;
            for (Pattern p : patterns) {
                s = p.matcher(s).replaceFirst("").replaceAll("[～~\\-—:：\\s]+$", "").trim();
            }
            if (s.equals(old)) {
                break;
            }
        }
        return s;
    }

    public String normalize(String s) {
        if (s == null) {
            return "";
        }
        String t = Normalizer.normalize(s, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            int idx = indexOf(T2S_SOURCE, c);
            sb.append(idx >= 0 ? T2S_TARGET[idx] : c);
        }
        return sb.toString().toLowerCase(Locale.ROOT).replaceAll("[^0-9a-z\\u3040-\\u30ff\\u3400-\\u9fff]+", "");
    }

    private int indexOf(char[] arr, char c) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == c) return i;
        }
        return -1;
    }

    public static class SeasonInfo {
        public final Set<Integer> strong;
        public final Set<Integer> code;
        public final List<int[]> ranges;

        public SeasonInfo(Set<Integer> strong, Set<Integer> code, List<int[]> ranges) {
            this.strong = strong;
            this.code = code;
            this.ranges = ranges;
        }
    }
}
