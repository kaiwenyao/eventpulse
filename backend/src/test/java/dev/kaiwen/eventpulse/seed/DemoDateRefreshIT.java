package dev.kaiwen.eventpulse.seed;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import dev.kaiwen.eventpulse.domain.EventStatus;
import dev.kaiwen.eventpulse.repository.SeedRunRepository;

/**
 * 演示数据日期刷新（真实 PostgreSQL + seeder Profile）：
 * 播种 → 把整个演示世界回拨 60 天并让活动「过期」→ 带 key 刷新 →
 * 每个演示活动相对锚点的偏移和状态恢复到刚播种时；真实活动不动；同一个 key 不会再执行。
 *
 * 用独立容器而不是 SharedPostgres：这里会写入整套演示数据，不能污染其他 IT 的库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "spring.profiles.active=seeder")
@Testcontainers(disabledWithoutDocker = true)
class DemoDateRefreshIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /** 真实的 DataSeeder 跑完会 System.exit。 */
    @MockitoBean
    DataSeeder dataSeeder;

    @Autowired
    SeedRunRepository seedRuns;
    @Autowired
    DemoDataSeeder demoData;
    @Autowired
    DemoDateRefresher refresher;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate tx;

    private boolean run(String refreshKey) {
        SeederService service = new SeederService(seedRuns, demoData, refresher, "demo-v1", refreshKey);
        return Boolean.TRUE.equals(tx.execute(status -> service.seed()));
    }

    @Test
    void staleDemoWorldIsShiftedBackToTodayExactlyOncePerKey() {
        assertThat(run("")).isTrue();
        Map<String, Long> seededOffsets = startOffsetsFromAnchor();
        assertThat(seededOffsets).hasSize(DemoCatalog.EVENTS.size());

        long realEventId = insertRealEvent();
        ageEverything(Duration.ofDays(60));
        assertThat(publishedInFuture()).isZero();

        Instant before = Instant.now();
        assertThat(run("it-1")).isTrue();

        // 1. 锚点移到刷新时刻，每个演示活动相对锚点的偏移与刚播种时一致（误差只来自秒级取整）。
        Instant anchor = anchorOf("demo-v1");
        assertThat(anchor).isAfterOrEqualTo(before.minusSeconds(1));
        Map<String, Long> refreshedOffsets = startOffsetsFromAnchor();
        seededOffsets.forEach((title, offset) ->
                assertThat(refreshedOffsets.get(title)).as(title).isBetween(offset - 2, offset + 2));

        // 2. 状态恢复为目录原值；有活动重新可售。
        for (DemoCatalog.EventSpec spec : DemoCatalog.EVENTS) {
            assertThat(statusOf(spec.title())).as(spec.title()).isEqualTo(spec.status());
        }
        assertThat(publishedInFuture()).isPositive();

        // 3. 历史跟着移动，但不会跑到未来；空的次要时间保持为空。
        Timestamp now = Timestamp.from(Instant.now());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE created_at > ?", Long.class, now)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tickets WHERE checked_in_at > ?", Long.class, now)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM bookings WHERE status = 'CONFIRMED' AND cancelled_at IS NOT NULL", Long.class))
                .isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM events WHERE status <> 'CANCELLED' AND cancelled_at IS NOT NULL", Long.class))
                .isZero();
        assertThat(jdbc.queryForObject(
                "SELECT max(metric_date) FROM event_daily_metrics", java.sql.Date.class).toLocalDate())
                .isAfterOrEqualTo(java.time.LocalDate.now().minusDays(1));

        // 4. 非演示主办方的同名活动不受影响。
        assertThat(jdbc.queryForObject("SELECT status FROM events WHERE id = ?", String.class, realEventId))
                .isEqualTo(EventStatus.FINISHED);

        // 5. 同一个 key 再跑一次不做任何事；空 key 也不做事。
        Instant anchorAfterFirst = anchorOf("demo-v1");
        assertThat(run("it-1")).isFalse();
        assertThat(run("")).isFalse();
        assertThat(anchorOf("demo-v1")).isEqualTo(anchorAfterFirst);
        assertThat(seedRuns.existsById("refresh:it-1")).isTrue();

        // 6. 新 key 但距上次锚点不足一天：记下 key，不平移，锚点也不动。
        Map<String, Long> beforeNoop = startOffsetsFromAnchor();
        assertThat(run("it-2")).isTrue();
        assertThat(seedRuns.existsById("refresh:it-2")).isTrue();
        assertThat(anchorOf("demo-v1")).isEqualTo(anchorAfterFirst);
        assertThat(startOffsetsFromAnchor()).isEqualTo(beforeNoop);
    }

    /** 每个演示活动的 starts_at 相对 demo-v1 锚点的秒数。 */
    private Map<String, Long> startOffsetsFromAnchor() {
        Map<String, Long> offsets = new HashMap<>();
        jdbc.query("""
                SELECT e.title, EXTRACT(EPOCH FROM (e.starts_at - r.completed_at))::bigint AS offset_seconds
                FROM events e JOIN users u ON u.id = e.organiser_id, seed_runs r
                WHERE r.seed_name = 'demo-v1' AND u.email LIKE '%@eventpulse.dev'
                """, rs -> {
            offsets.put(rs.getString("title"), rs.getLong("offset_seconds"));
        });
        return offsets;
    }

    private Instant anchorOf(String seedName) {
        return seedRuns.findById(seedName).orElseThrow().getCompletedAt();
    }

    private String statusOf(String title) {
        List<String> statuses = jdbc.queryForList("""
                SELECT e.status FROM events e JOIN users u ON u.id = e.organiser_id
                WHERE e.title = ? AND u.email LIKE '%@eventpulse.dev'
                """, String.class, title);
        assertThat(statuses).as(title).hasSize(1);
        return statuses.get(0);
    }

    private long publishedInFuture() {
        return jdbc.queryForObject("SELECT count(*) FROM events WHERE status = 'PUBLISHED' AND starts_at > now()",
                Long.class);
    }

    /** 一个真实用户创建的、与演示活动同名的已结束活动。 */
    private long insertRealEvent() {
        Long organiser = jdbc.queryForObject("""
                INSERT INTO users (email, password, name, role, wallet_cents)
                VALUES ('real-organiser@it.test', 'x', 'Real', 'ORGANISER', 0) RETURNING id
                """, Long.class);
        String title = DemoCatalog.EVENTS.get(0).title();
        return jdbc.queryForObject("""
                INSERT INTO events (title, category, city, starts_at, ends_at, price_cents, capacity,
                                    organiser_id, status)
                VALUES (?, 'music', 'Berlin', now() - INTERVAL '3 days', now() - INTERVAL '2 days', 0, 10, ?, 'FINISHED')
                RETURNING id
                """, Long.class, title, organiser);
    }

    /** 模拟「播种后过了 age」：所有时间往回拨，再按生命周期任务的规则推进状态。 */
    private void ageEverything(Duration age) {
        long s = age.toSeconds();
        String back = " - " + s + " * INTERVAL '1 second'";
        jdbc.update("UPDATE seed_runs SET completed_at = completed_at" + back);
        jdbc.update("UPDATE events SET starts_at = starts_at" + back + ", ends_at = ends_at" + back
                + ", sales_start_at = sales_start_at" + back + ", sales_end_at = sales_end_at" + back
                + ", cancelled_at = cancelled_at" + back + ", archived_at = archived_at" + back
                + ", created_at = created_at" + back
                + " WHERE organiser_id IN (SELECT id FROM users WHERE email LIKE '%@eventpulse.dev')");
        jdbc.update("UPDATE bookings SET created_at = created_at" + back + ", cancelled_at = cancelled_at" + back);
        jdbc.update("UPDATE tickets SET created_at = created_at" + back + ", checked_in_at = checked_in_at" + back);
        jdbc.update("UPDATE notifications SET created_at = created_at" + back + ", read_at = read_at" + back);
        jdbc.update("UPDATE event_favourites SET created_at = created_at" + back);
        jdbc.update("UPDATE interactions SET created_at = created_at" + back);
        // 主键 (event_id, metric_date)：整体减天数时按日期升序更新不会撞键。
        jdbc.update("UPDATE event_daily_metrics SET metric_date = metric_date - " + age.toDays());
        jdbc.update("UPDATE events SET status = 'ONGOING' WHERE status = 'PUBLISHED' AND starts_at <= now()");
        jdbc.update("UPDATE events SET status = 'FINISHED' WHERE status = 'ONGOING' AND ends_at <= now()");
    }
}
