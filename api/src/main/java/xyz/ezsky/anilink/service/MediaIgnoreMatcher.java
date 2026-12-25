package xyz.ezsky.anilink.service;

import xyz.ezsky.anilink.model.entity.MediaIgnoreRule;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 媒体忽略规则的纯内存求值器（不访问数据库，便于单测）。
 *
 * <p>匹配统一在 Java 侧完成：路径统一为相对媒体库根的 {@code /} 分隔形式，
 * 比较大小写不敏感，从而保证 H2 与 PostgreSQL 行为一致。</p>
 *
 * <p>冲突处理：类型优先级 FILE &gt; DIRECTORY &gt; GLOB；同类型字面量更长（更具体）者优先；
 * 仍然相同则 INCLUDE 优先，从而允许单个文件通过 FILE INCLUDE 例外从目录/通配规则中脱身。</p>
 */
public final class MediaIgnoreMatcher {

    private final List<CompiledRule> rules;

    public MediaIgnoreMatcher(Collection<MediaIgnoreRule> rules) {
        List<CompiledRule> compiled = new ArrayList<>();
        if (rules != null) {
            for (MediaIgnoreRule rule : rules) {
                CompiledRule compiledRule = CompiledRule.from(rule);
                if (compiledRule != null) {
                    compiled.add(compiledRule);
                }
            }
        }
        this.rules = List.copyOf(compiled);
    }

    public static MediaIgnoreMatcher empty() {
        return new MediaIgnoreMatcher(List.of());
    }

    /**
     * 判断媒体库内某个绝对路径是否命中忽略。
     */
    public boolean isIgnored(Path libraryRoot, Path filePath) {
        if (filePath == null) {
            return false;
        }
        Path abs = filePath.toAbsolutePath().normalize();
        String rel = "";
        if (libraryRoot != null) {
            Path root = libraryRoot.toAbsolutePath().normalize();
            if (abs.startsWith(root)) {
                rel = root.relativize(abs).toString();
            }
        }
        String fileName = abs.getFileName() == null ? "" : abs.getFileName().toString();
        return resolve(rel, fileName).map(r -> r.effect == MediaIgnoreRule.RuleEffect.IGNORE).orElse(false);
    }

    /**
     * 返回决定该路径忽略与否的规则 ID；没有命中返回空。
     */
    public Optional<Long> resolveRuleId(String relativePath, String fileName) {
        return resolve(relativePath, fileName).map(r -> r.id);
    }

    private Optional<CompiledRule> resolve(String relativePath, String fileName) {
        String rel = normalizePath(relativePath);
        String name = fileName == null ? "" : fileName;
        CompiledRule best = null;
        for (CompiledRule candidate : rules) {
            if (!candidate.matches(rel, name)) {
                continue;
            }
            if (best == null || candidate.isHigherPriorityThan(best)) {
                best = candidate;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * 归一化路径：反斜杠转正斜杠、去掉开头/结尾的斜杠与开头的 ./。
     */
    public static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        String p = path.trim().replace('\\', '/');
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /**
     * 通配符转正则：** 匹配任意层级（后跟 / 时可匹配零层目录），* 匹配单层内任意字符，? 匹配单个非 / 字符，
     * 其余字符全部按字面量转义。
     */
    static Pattern compileGlob(String glob) {
        StringBuilder regex = new StringBuilder("^");
        int i = 0;
        int n = glob.length();
        while (i < n) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < n && glob.charAt(i + 1) == '*') {
                    int j = i;
                    while (j < n && glob.charAt(j) == '*') {
                        j++;
                    }
                    if (j < n && glob.charAt(j) == '/') {
                        regex.append("(?:.*/)?");
                        j++;
                    } else {
                        regex.append(".*");
                    }
                    i = j;
                } else {
                    regex.append("[^/]*");
                    i++;
                }
            } else if (c == '?') {
                regex.append("[^/]");
                i++;
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
                i++;
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static final class CompiledRule {
        private final Long id;
        private final MediaIgnoreRule.RuleType type;
        private final MediaIgnoreRule.RuleEffect effect;
        private final String pattern;
        private final String lowerPattern;
        private final Pattern globRegex;
        private final boolean globOnFileName;
        private final int priority;
        private final int specificity;

        private CompiledRule(MediaIgnoreRule rule, MediaIgnoreRule.RuleType type,
                             MediaIgnoreRule.RuleEffect effect, String pattern) {
            this.id = rule.getId();
            this.type = type;
            this.effect = effect;
            this.pattern = pattern;
            this.lowerPattern = pattern.toLowerCase(Locale.ROOT);
            if (type == MediaIgnoreRule.RuleType.GLOB) {
                this.globOnFileName = !pattern.contains("/");
                this.globRegex = compileGlob(pattern);
                int literal = 0;
                for (int i = 0; i < pattern.length(); i++) {
                    char c = pattern.charAt(i);
                    if (c != '*' && c != '?') {
                        literal++;
                    }
                }
                this.specificity = literal;
                this.priority = 1;
            } else {
                this.globOnFileName = false;
                this.globRegex = null;
                this.specificity = pattern.length();
                this.priority = type == MediaIgnoreRule.RuleType.FILE ? 3 : 2;
            }
        }

        static CompiledRule from(MediaIgnoreRule rule) {
            if (rule == null || rule.getRuleType() == null || !Boolean.TRUE.equals(rule.getEnabled())) {
                return null;
            }
            String pattern = normalizePath(rule.getPattern());
            if (pattern.isEmpty()) {
                return null;
            }
            MediaIgnoreRule.RuleEffect effect = rule.getEffect() == null
                    ? MediaIgnoreRule.RuleEffect.IGNORE : rule.getEffect();
            try {
                return new CompiledRule(rule, rule.getRuleType(), effect, pattern);
            } catch (RuntimeException e) {
                return null;
            }
        }

        boolean matches(String rel, String fileName) {
            switch (type) {
                case FILE:
                    return rel.toLowerCase(Locale.ROOT).equals(lowerPattern);
                case DIRECTORY: {
                    String lowerRel = rel.toLowerCase(Locale.ROOT);
                    return lowerRel.equals(lowerPattern) || lowerRel.startsWith(lowerPattern + "/");
                }
                case GLOB:
                default: {
                    if (globOnFileName) {
                        return globRegex.matcher(fileName).matches();
                    }
                    return globRegex.matcher(rel).matches();
                }
            }
        }

        boolean isHigherPriorityThan(CompiledRule other) {
            if (priority != other.priority) {
                return priority > other.priority;
            }
            if (specificity != other.specificity) {
                return specificity > other.specificity;
            }
            if (effect != other.effect) {
                return effect == MediaIgnoreRule.RuleEffect.INCLUDE;
            }
            long selfId = id == null ? 0L : id;
            long otherId = other.id == null ? 0L : other.id;
            return selfId > otherId;
        }
    }
}
