package xyz.ezsky.anilink.config;

import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.session.SaSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.Serializable;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PersistentSaTokenDao 的持久化与 TTL 语义测试（内存 H2，PostgreSQL 兼容模式）。
 */
class PersistentSaTokenDaoTest {

    private JdbcTemplate jdbcTemplate;
    private PersistentSaTokenDao dao;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:satoken_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("""
                CREATE TABLE sa_token_store (
                    store_key VARCHAR(255) PRIMARY KEY,
                    value_kind VARCHAR(1) NOT NULL,
                    store_value TEXT NOT NULL,
                    expires_at BIGINT NOT NULL
                )
                """);
        dao = new PersistentSaTokenDao(jdbcTemplate);
    }

    @Test
    void tokenValueAndFixedExpirySurviveNewDaoInstance() {
        dao.set("ani-link-token:login:token:abc", "1001", 600L);

        // 模拟容器重启：旧实例丢弃，仅数据库保留。
        PersistentSaTokenDao restarted = new PersistentSaTokenDao(jdbcTemplate);
        assertThat(restarted.get("ani-link-token:login:token:abc")).isEqualTo("1001");
        assertThat(restarted.getTimeout("ani-link-token:login:token:abc"))
                .isBetween(595L, 600L);

        // 更新值不改变到期时间；更新 TTL 才改变到期时间。
        long before = restarted.getTimeout("ani-link-token:login:token:abc");
        restarted.update("ani-link-token:login:token:abc", "1002");
        assertThat(restarted.get("ani-link-token:login:token:abc")).isEqualTo("1002");
        assertThat(restarted.getTimeout("ani-link-token:login:token:abc")).isBetween(before - 2, before);

        restarted.updateTimeout("ani-link-token:login:token:abc", -1L);
        assertThat(restarted.getTimeout("ani-link-token:login:token:abc")).isEqualTo(-1L);
        assertThat(restarted.get("ani-link-token:login:token:abc")).isEqualTo("1002");

        restarted.delete("ani-link-token:login:token:abc");
        assertThat(restarted.get("ani-link-token:login:token:abc")).isNull();
        assertThat(restarted.getTimeout("ani-link-token:login:token:abc")).isEqualTo(-2L);
    }

    @Test
    void objectValueIsSerializedAndReadBack() {
        SampleSession session = new SampleSession("sid-1", 42);
        dao.setObject("ani-link-token:login:session:1001", session, 300L);

        PersistentSaTokenDao restarted = new PersistentSaTokenDao(jdbcTemplate);
        Object raw = restarted.getObject("ani-link-token:login:session:1001");
        assertThat(raw).isInstanceOf(SampleSession.class);
        SampleSession loaded = restarted.getObject("ani-link-token:login:session:1001", SampleSession.class);
        assertThat(loaded).isNotNull();
        assertThat(loaded.id).isEqualTo("sid-1");
        assertThat(loaded.count).isEqualTo(42);
        assertThat(restarted.getObject("ani-link-token:login:session:1001", String.class)).isNull();
    }

    @Test
    void saSessionRoundTripsThroughJdkSerialization() {
        SaSession session = new SaSession("session-1");
        session.set("loginId", 1001L);
        session.set("name", "alice");
        dao.setObject("ani-link-token:login:session:1001", session, 300L);

        SaSession loaded = new PersistentSaTokenDao(jdbcTemplate)
                .getObject("ani-link-token:login:session:1001", SaSession.class);
        assertThat(loaded).isNotNull();
        assertThat(loaded.getId()).isEqualTo("session-1");
        assertThat(loaded.get("loginId")).isEqualTo(1001L);
        assertThat(loaded.get("name")).isEqualTo("alice");
    }

    @Test
    void expiredRecordIsTreatedAsMissingAndCleanedUp() throws Exception {
        dao.set("expired-key", "v", 1L);
        Thread.sleep(1100L);

        assertThat(dao.get("expired-key")).isNull();
        assertThat(dao.getTimeout("expired-key")).isEqualTo(-2L);
        Integer remaining = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sa_token_store WHERE store_key = 'expired-key'", Integer.class);
        assertThat(remaining).isZero();
    }

    @Test
    void searchDataFiltersPrefixKeywordAndSkipsExpired() {
        dao.set("ani-link-token:login:token:a1", "1", -1L);
        dao.set("ani-link-token:login:token:b2", "2", -1L);
        dao.set("ani-link-token:login:token:c3", "3", -1L);
        dao.set("other:key", "4", -1L);

        assertThat(dao.searchData("ani-link-token:login:token:", "b", 0, 10, true))
                .containsExactly("ani-link-token:login:token:b2");
        assertThat(dao.searchData("ani-link-token:login:token:", null, 0, 10, true))
                .hasSize(3);
    }

    static class SampleSession implements Serializable {
        public String id;
        public int count;

        SampleSession() {
        }

        SampleSession(String id, int count) {
            this.id = id;
            this.count = count;
        }
    }
}
