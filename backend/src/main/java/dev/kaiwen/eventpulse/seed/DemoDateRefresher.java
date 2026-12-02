package dev.kaiwen.eventpulse.seed;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import dev.kaiwen.eventpulse.seed.DemoCatalog.EventSpec;

/**
 * 演示数据日期刷新：把演示活动和它们的历史整体往后平移 {@code now - anchor}，
 * 让「刚播种时」的相对时间线（未开始 / 进行中 / 已结束）重新对上今天。
 *
 * <p>为什么要有它：{@link DemoCatalog} 的时间都是相对播种时刻的偏移，
 * 播种只执行一次，之后生命周期任务会把到点的活动推进到 FINISHED，
 * 几周后首页就没有可买票的活动了。
 *
 * <p>范围与约束：
 * <ul>
 *   <li>只动 {@link DemoCatalog#EVENTS} 里的活动（按标题 + 演示主办方账号匹配），
 *       真实用户创建的活动不受影响；状态恢复为目录里的原值。</li>
 *   <li>关联的订单、票、通知、收藏、行为流水只平移 {@code created_at <= anchor}
 *       的行，平移后不会晚于 now；次要时间列（取消 / 核销 / 已读）同样封顶到 now，
 *       为空的保持为空。</li>
 *   <li>每日统计按天数平移，与已有日期冲突时合并计数。</li>
 *   <li>不改 ID、余额、库存，也不改钱包流水：流水按序号记账，是财务记录，不随演示时间移动。</li>
 * </ul>
 *
 * <p>必须在调用方的事务里执行（{@link SeederService}），失败整体回滚。
 */
@Component
public class DemoDateRefresher {

    private static final Logger log = LoggerFactory.getLogger(DemoDateRefresher.class);

    /** 距离上次锚点不足一天就不平移：刚播种或刚刷新过的库没有必要动。 */
    static final Duration MIN_SHIFT = Duration.ofDays(1);

    private final JdbcTemplate jdbc;

    public DemoDateRefresher(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 平移结果；{@code shifted} 为 false 表示距锚点太近，什么都没改。 */
    public record Result(boolean shifted, Duration shift, int events, int bookings, int tickets,
            int notifications, int favourites, int interactions, int metrics) {

        static Result skipped(Duration shift) {
            return new Result(false, shift, 0, 0, 0, 0, 0, 0, 0);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Result refresh(Instant anchor, Instant now) {
        Duration shift = Duration.between(anchor, now);
        if (shift.compareTo(MIN_SHIFT) < 0) {
            log.info("演示数据距上次锚点仅 {}，不需要平移", shift);
            return Result.skipped(shift);
        }
        long seconds = shift.toSeconds();
        long days = Math.round(seconds / 86400.0);
        Timestamp anchorTs = Timestamp.from(anchor);
        Timestamp nowTs = Timestamp.from(now);

        collectDemoEvents();

        int events = jdbc.update("""
                UPDATE events e SET
                    starts_at      = e.starts_at + ? * INTERVAL '1 second',
                    ends_at        = e.ends_at + ? * INTERVAL '1 second',
                    sales_start_at = e.sales_start_at + ? * INTERVAL '1 second',
                    sales_end_at   = e.sales_end_at + ? * INTERVAL '1 second',
                    cancelled_at   = CASE WHEN e.cancelled_at IS NULL THEN NULL ELSE LEAST(e.cancelled_at + ? * INTERVAL '1 second', ?) END,
                    archived_at    = CASE WHEN e.archived_at IS NULL THEN NULL ELSE LEAST(e.archived_at + ? * INTERVAL '1 second', ?) END,
                    created_at     = LEAST(e.created_at + ? * INTERVAL '1 second', ?),
                    status         = d.seed_status,
                    updated_at     = ?,
                    version        = e.version + 1
                FROM demo_refresh_events d
                WHERE e.id = d.id
                """, seconds, seconds, seconds, seconds, seconds, nowTs, seconds, nowTs, seconds, nowTs, nowTs);

        int bookings = jdbc.update("""
                UPDATE bookings SET
                    created_at   = created_at + ? * INTERVAL '1 second',
                    cancelled_at = CASE WHEN cancelled_at IS NULL THEN NULL ELSE LEAST(cancelled_at + ? * INTERVAL '1 second', ?) END
                WHERE event_id IN (SELECT id FROM demo_refresh_events) AND created_at <= ?
                """, seconds, seconds, nowTs, anchorTs);

        int tickets = jdbc.update("""
                UPDATE tickets SET
                    created_at    = created_at + ? * INTERVAL '1 second',
                    checked_in_at = CASE WHEN checked_in_at IS NULL THEN NULL ELSE LEAST(checked_in_at + ? * INTERVAL '1 second', ?) END,
                    revoked_at    = CASE WHEN revoked_at IS NULL THEN NULL ELSE LEAST(revoked_at + ? * INTERVAL '1 second', ?) END
                WHERE event_id IN (SELECT id FROM demo_refresh_events) AND created_at <= ?
                """, seconds, seconds, nowTs, seconds, nowTs, anchorTs);

        int notifications = jdbc.update("""
                UPDATE notifications SET
                    created_at = created_at + ? * INTERVAL '1 second',
                    read_at    = CASE WHEN read_at IS NULL THEN NULL ELSE LEAST(read_at + ? * INTERVAL '1 second', ?) END
                WHERE event_id IN (SELECT id FROM demo_refresh_events) AND created_at <= ?
                """, seconds, seconds, nowTs, anchorTs);

        int favourites = jdbc.update("""
                UPDATE event_favourites SET created_at = created_at + ? * INTERVAL '1 second'
                WHERE event_id IN (SELECT id FROM demo_refresh_events) AND created_at <= ?
                """, seconds, anchorTs);

        int interactions = jdbc.update("""
                UPDATE interactions SET created_at = created_at + ? * INTERVAL '1 second'
                WHERE event_id IN (SELECT id FROM demo_refresh_events) AND created_at <= ?
                """, seconds, anchorTs);

        int metrics = shiftDailyMetrics(days, LocalDate.ofInstant(anchor, ZoneId.systemDefault()));

        Result result = new Result(true, shift, events, bookings, tickets, notifications, favourites, interactions, metrics);
        log.info("演示数据平移 {}（{} 天）：{}", shift, days, result);
        return result;
    }

    /** 临时表记录要平移的演示活动及其目录状态，事务结束自动删除。 */
    private void collectDemoEvents() {
        jdbc.execute("""
                CREATE TEMP TABLE IF NOT EXISTS demo_refresh_events (
                    id          BIGINT PRIMARY KEY,
                    seed_status VARCHAR(20) NOT NULL
                ) ON COMMIT DROP
                """);
        jdbc.update("DELETE FROM demo_refresh_events");
        for (EventSpec spec : DemoCatalog.EVENTS) {
            String organiserEmail = DemoCatalog.USERS
                    .get(DemoCatalog.ORGANISER_INDEXES.get(spec.organiserIndex()))
                    .email();
            jdbc.update("""
                    INSERT INTO demo_refresh_events (id, seed_status)
                    SELECT e.id, ? FROM events e JOIN users u ON u.id = e.organiser_id
                    WHERE e.title = ? AND u.email = ?
                    ON CONFLICT (id) DO NOTHING
                    """, spec.status(), spec.title(), organiserEmail);
        }
    }

    /**
     * 每日统计主键是 (event_id, metric_date)，原地 UPDATE 会在中途撞主键，
     * 所以先搬到临时表、删掉原行，再按新日期写回；新日期已有数据（真实流量）时把计数加上去。
     * 只搬锚点当天及以前的行，锚点之后真实流量产生的统计留在原处。
     */
    private int shiftDailyMetrics(long days, LocalDate anchorDate) {
        if (days == 0) {
            return 0;
        }
        java.sql.Date cutoff = java.sql.Date.valueOf(anchorDate);
        jdbc.execute("CREATE TEMP TABLE demo_refresh_metrics (LIKE event_daily_metrics) ON COMMIT DROP");
        jdbc.update("""
                INSERT INTO demo_refresh_metrics
                SELECT * FROM event_daily_metrics
                WHERE event_id IN (SELECT id FROM demo_refresh_events) AND metric_date <= ?
                """, cutoff);
        jdbc.update("""
                DELETE FROM event_daily_metrics
                WHERE event_id IN (SELECT id FROM demo_refresh_events) AND metric_date <= ?
                """, cutoff);
        return jdbc.update("""
                INSERT INTO event_daily_metrics
                    (event_id, metric_date, views, clicks, saves, unsaves, bookings, tickets, cancels, check_ins)
                SELECT event_id, metric_date + ?::int, views, clicks, saves, unsaves, bookings, tickets, cancels, check_ins
                FROM demo_refresh_metrics
                ON CONFLICT (event_id, metric_date) DO UPDATE SET
                    views     = event_daily_metrics.views + EXCLUDED.views,
                    clicks    = event_daily_metrics.clicks + EXCLUDED.clicks,
                    saves     = event_daily_metrics.saves + EXCLUDED.saves,
                    unsaves   = event_daily_metrics.unsaves + EXCLUDED.unsaves,
                    bookings  = event_daily_metrics.bookings + EXCLUDED.bookings,
                    tickets   = event_daily_metrics.tickets + EXCLUDED.tickets,
                    cancels   = event_daily_metrics.cancels + EXCLUDED.cancels,
                    check_ins = event_daily_metrics.check_ins + EXCLUDED.check_ins
                """, days);
    }
}
