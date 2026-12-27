package xyz.ezsky.anilink.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 系统角色层级定义。
 *
 * <p>角色按权限从低到高排列：普通用户 &lt; 高级用户 &lt; 管理员 &lt; 超级管理员。
 * 自动补全追番等功能使用“达到指定角色层级即可”的判断，而不是只认单个角色码。</p>
 */
public final class RoleLevels {

    public static final String USER = "user";
    public static final String ADVANCED_USER = "advanced-user";
    public static final String ADMIN = "admin";
    public static final String SUPER_ADMIN = "super-admin";

    private static final Map<String, Integer> LEVELS = Map.of(
            USER, 1,
            ADVANCED_USER, 2,
            ADMIN, 3,
            SUPER_ADMIN, 4
    );

    private RoleLevels() {
    }

    public static Integer levelOf(String roleCode) {
        if (roleCode == null) {
            return null;
        }
        return LEVELS.get(roleCode.trim());
    }

    public static boolean isKnownRole(String roleCode) {
        return levelOf(roleCode) != null;
    }

    public static String normalizeRole(String roleCode, String defaultRole) {
        if (roleCode == null || roleCode.isBlank()) {
            return defaultRole;
        }
        String normalized = roleCode.trim();
        return LEVELS.containsKey(normalized) ? normalized : defaultRole;
    }

    /**
     * 判断用户是否达到 requiredRole 要求的层级。
     * 未知角色配置回退为精确角色码匹配，与远程访问鉴权保持一致。
     */
    public static boolean hasAtLeast(Collection<String> userRoles, String requiredRole) {
        if (userRoles == null || userRoles.isEmpty()) {
            return false;
        }
        String normalizedRequired = requiredRole == null || requiredRole.isBlank()
                ? USER : requiredRole.trim();
        Integer requiredLevel = LEVELS.get(normalizedRequired);
        if (requiredLevel == null) {
            return userRoles.contains(normalizedRequired);
        }
        for (String role : userRoles) {
            Integer level = levelOf(role);
            if (level != null && level >= requiredLevel) {
                return true;
            }
            if (normalizedRequired.equals(role)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> orderedRoles() {
        return List.of(USER, ADVANCED_USER, ADMIN, SUPER_ADMIN);
    }
}
