package xyz.ezsky.anilink.config;

import cn.dev33.satoken.dao.auto.SaTokenDaoByStringFollowObject;
import cn.dev33.satoken.util.SaFoxUtil;
import lombok.extern.log4j.Log4j2;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Base64;
import java.util.List;

/**
 * 基于数据库的 Sa-Token 存储。
 *
 * <p>默认的 {@code SaTokenDaoDefaultImpl} 把登录态放在 JVM 内存里，容器一重启就会全部丢失，
 * 用户被迫重新登录。这里把 token 映射、会话等数据落到与业务共用的数据库，
 * 每条记录在写入时就固定了绝对过期时间（{@code expires_at}），重启不会重置或延长 TTL：
 * 签发多久就保留多久。</p>
 *
 * <p>字符串值原样存文本（kind=S），对象值用 Sa-Token 自己的序列化器序列化后 Base64
 * 存文本（kind=O），避免 H2 / PostgreSQL 之间 BLOB 类型差异。</p>
 */
@Component
@Log4j2
public class PersistentSaTokenDao implements SaTokenDaoByStringFollowObject {

    private static final String KIND_STRING = "S";
    private static final String KIND_OBJECT = "O";
    private static final long NEVER_EXPIRE = -1L;
    private static final long NOT_VALUE_EXPIRE = -2L;

    private final JdbcTemplate jdbcTemplate;

    /** 延迟探测，避免在 DataSource 尚未就绪时做数据库判断。 */
    private volatile Boolean postgres;

    public PersistentSaTokenDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String get(String key) {
        Object value = getObject(key);
        return value instanceof String ? (String) value : null;
    }

    @Override
    public void set(String key, String value, long timeout) {
        setObject(key, value, timeout);
    }

    @Override
    public void update(String key, String value) {
        updateObject(key, value);
    }

    @Override
    public void delete(String key) {
        deleteObject(key);
    }

    @Override
    public long getTimeout(String key) {
        return getObjectTimeout(key);
    }

    @Override
    public void updateTimeout(String key, long timeout) {
        updateObjectTimeout(key, timeout);
    }

    @Override
    public Object getObject(String key) {
        List<StoredValue> rows = jdbcTemplate.query(
                "SELECT value_kind, store_value, expires_at FROM sa_token_store WHERE store_key = ?",
                (rs, rowNum) -> new StoredValue(
                        rs.getString("value_kind"),
                        rs.getString("store_value"),
                        rs.getLong("expires_at")),
                key);
        if (rows.isEmpty()) {
            return null;
        }
        StoredValue row = rows.get(0);
        long now = System.currentTimeMillis();
        if (row.expiresAt() != NEVER_EXPIRE && row.expiresAt() <= now) {
            deleteObject(key);
            return null;
        }
        if (KIND_STRING.equals(row.kind())) {
            return row.value();
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(row.value());
            return deserializeObject(bytes);
        } catch (Exception e) {
            log.warn("Failed to deserialize Sa-Token value for key={}", key, e);
            deleteObject(key);
            return null;
        }
    }

    @Override
    public <T> T getObject(String key, Class<T> type) {
        Object value = getObject(key);
        if (value == null) {
            return null;
        }
        if (!type.isInstance(value)) {
            log.warn("Unexpected Sa-Token value type for key={}: expected {}, got {}",
                    key, type.getName(), value.getClass().getName());
            return null;
        }
        return type.cast(value);
    }

    @Override
    public void setObject(String key, Object object, long timeout) {
        // 与 Sa-Token 内存实现保持一致：0 / <= -2 表示不写入。
        if (timeout == 0 || timeout <= NOT_VALUE_EXPIRE) {
            return;
        }
        long expiresAt = timeout == NEVER_EXPIRE
                ? NEVER_EXPIRE
                : System.currentTimeMillis() + timeout * 1000L;
        String kind;
        String value;
        if (object instanceof String) {
            kind = KIND_STRING;
            value = (String) object;
        } else if (object == null) {
            kind = KIND_STRING;
            value = "";
        } else {
            kind = KIND_OBJECT;
            try {
                byte[] bytes = serializeObject(object);
                value = Base64.getEncoder().encodeToString(bytes);
            } catch (Exception e) {
                log.error("Failed to serialize Sa-Token value for key={}", key, e);
                return;
            }
        }
        upsert(key, kind, value, expiresAt);
    }

    @Override
    public void updateObject(String key, Object object) {
        Long expiresAt = findExpiresAt(key);
        long now = System.currentTimeMillis();
        if (expiresAt == null) {
            return;
        }
        if (expiresAt != NEVER_EXPIRE && expiresAt <= now) {
            deleteObject(key);
            return;
        }
        String kind;
        String value;
        if (object instanceof String) {
            kind = KIND_STRING;
            value = (String) object;
        } else if (object == null) {
            kind = KIND_STRING;
            value = "";
        } else {
            kind = KIND_OBJECT;
            try {
                byte[] bytes = serializeObject(object);
                value = Base64.getEncoder().encodeToString(bytes);
            } catch (Exception e) {
                log.error("Failed to serialize Sa-Token value for key={}", key, e);
                return;
            }
        }
        jdbcTemplate.update(
                "UPDATE sa_token_store SET value_kind = ?, store_value = ? WHERE store_key = ?",
                kind, value, key);
    }

    @Override
    public void deleteObject(String key) {
        jdbcTemplate.update("DELETE FROM sa_token_store WHERE store_key = ?", key);
    }

    @Override
    public long getObjectTimeout(String key) {
        Long expiresAt = findExpiresAt(key);
        if (expiresAt == null) {
            return NOT_VALUE_EXPIRE;
        }
        if (expiresAt == NEVER_EXPIRE) {
            return NEVER_EXPIRE;
        }
        long remaining = (expiresAt - System.currentTimeMillis()) / 1000L;
        if (remaining < 0) {
            deleteObject(key);
            return NOT_VALUE_EXPIRE;
        }
        return remaining;
    }

    @Override
    public void updateObjectTimeout(String key, long timeout) {
        long expiresAt = timeout == NEVER_EXPIRE
                ? NEVER_EXPIRE
                : System.currentTimeMillis() + timeout * 1000L;
        jdbcTemplate.update(
                "UPDATE sa_token_store SET expires_at = ? WHERE store_key = ?",
                expiresAt, key);
    }

    @Override
    public List<String> searchData(String prefix, String keyword, int start, int size, boolean sortType) {
        long now = System.currentTimeMillis();
        List<String> keys = jdbcTemplate.queryForList(
                "SELECT store_key FROM sa_token_store "
                        + "WHERE store_key LIKE ? AND (expires_at = -1 OR expires_at > ?) "
                        + "ORDER BY store_key",
                String.class,
                prefix + "%",
                now);
        return SaFoxUtil.searchList(keys, prefix, keyword, start, size, sortType);
    }

    /** 定期清理过期记录，避免表无限增长。 */
    @Scheduled(fixedDelay = 10 * 60 * 1000L, initialDelay = 10 * 60 * 1000L)
    public void cleanupExpired() {
        try {
            int removed = jdbcTemplate.update(
                    "DELETE FROM sa_token_store WHERE expires_at <> -1 AND expires_at <= ?",
                    System.currentTimeMillis());
            if (removed > 0) {
                log.debug("Cleaned {} expired Sa-Token records", removed);
            }
        } catch (Exception e) {
            log.warn("Failed to clean expired Sa-Token records", e);
        }
    }

    private Long findExpiresAt(String key) {
        List<Long> rows = jdbcTemplate.query(
                "SELECT expires_at FROM sa_token_store WHERE store_key = ?",
                (rs, rowNum) -> rs.getLong(1),
                key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void upsert(String key, String kind, String value, long expiresAt) {
        if (isPostgres()) {
            jdbcTemplate.update(
                    "INSERT INTO sa_token_store (store_key, value_kind, store_value, expires_at) "
                            + "VALUES (?, ?, ?, ?) "
                            + "ON CONFLICT (store_key) DO UPDATE SET "
                            + "value_kind = EXCLUDED.value_kind, "
                            + "store_value = EXCLUDED.store_value, "
                            + "expires_at = EXCLUDED.expires_at",
                    key, kind, value, expiresAt);
        } else {
            jdbcTemplate.update(
                    "MERGE INTO sa_token_store (store_key, value_kind, store_value, expires_at) "
                            + "KEY(store_key) VALUES (?, ?, ?, ?)",
                    key, kind, value, expiresAt);
        }
    }

    private static byte[] serializeObject(Object object) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(buffer)) {
            out.writeObject(object);
        }
        return buffer.toByteArray();
    }

    private static Object deserializeObject(byte[] bytes) throws Exception {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return in.readObject();
        }
    }

    private boolean isPostgres() {
        Boolean cached = postgres;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (postgres == null) {
                Boolean detected = jdbcTemplate.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>) conn ->
                        conn.getMetaData().getDatabaseProductName().toLowerCase().contains("postgres"));
                postgres = Boolean.TRUE.equals(detected);
            }
            return postgres;
        }
    }

    private record StoredValue(String kind, String value, long expiresAt) {
    }
}
