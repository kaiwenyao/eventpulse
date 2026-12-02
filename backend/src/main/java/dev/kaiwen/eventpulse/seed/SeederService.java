package dev.kaiwen.eventpulse.seed;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.kaiwen.eventpulse.entity.SeedRun;
import dev.kaiwen.eventpulse.repository.SeedRunRepository;

/**
 * 播种服务（仅 seeder Profile）：把演示数据写入放在一个数据库事务里，
 * 全部成功才提交并记录 seed_runs；中途失败全部回滚，不留下「已经完成」的记录。
 *
 * seed_name 唯一约束 + 提交前检查：Job 重试或人工重跑时，已完成的版本直接跳过，
 * 不会生成重复数据。
 *
 * 已播种的库可以用 {@code eventpulse.demo-refresh-key}（环境变量 DEMO_REFRESH_KEY）
 * 触发一次日期刷新（见 {@link DemoDateRefresher}）：同一个 key 只执行一次，
 * 执行记录 {@code refresh:<key>} 同样写在 seed_runs 里。key 为空时不刷新，
 * 所以 Argo CD 每次 Sync 重建 Job 都不会顺带改动数据。
 */
@Service
@Profile("seeder")
public class SeederService {

    private static final Logger log = LoggerFactory.getLogger(SeederService.class);

    private final SeedRunRepository seedRuns;
    private final DemoDataSeeder demoData;
    private final DemoDateRefresher dateRefresher;
    private final String seedName;
    private final String refreshKey;

    public SeederService(SeedRunRepository seedRuns, DemoDataSeeder demoData, DemoDateRefresher dateRefresher,
            @Value("${eventpulse.seed-name:demo-v1}") String seedName,
            @Value("${eventpulse.demo-refresh-key:}") String refreshKey) {
        this.seedRuns = seedRuns;
        this.demoData = demoData;
        this.dateRefresher = dateRefresher;
        this.seedName = seedName;
        this.refreshKey = refreshKey == null ? "" : refreshKey.trim();
    }

    /**
     * @return true 表示本次写入了数据（播种或日期刷新）；false 表示无事可做，直接跳过。
     */
    @Transactional
    public boolean seed() {
        if (!seedRuns.existsById(seedName)) {
            demoData.seed();
            seedRuns.save(new SeedRun(seedName, Instant.now()));
            log.info("Seed 「{}」播种完成", seedName);
            return true;
        }
        log.info("Seed 「{}」已经完成，跳过播种", seedName);
        return refreshDates();
    }

    private boolean refreshDates() {
        if (refreshKey.isEmpty()) {
            return false;
        }
        String marker = "refresh:" + refreshKey;
        if (seedRuns.existsById(marker)) {
            log.info("日期刷新「{}」已经执行过，跳过", refreshKey);
            return false;
        }
        SeedRun anchor = seedRuns.findById(seedName).orElseThrow();
        Instant now = Instant.now();
        if (dateRefresher.refresh(anchor.getCompletedAt(), now).shifted()) {
            // 锚点前移到本次刷新时刻：下次刷新只平移这之后流逝的时间。
            // 没有平移时锚点不动，否则每次跳过都会丢掉一段时间差。
            anchor.setCompletedAt(now);
            seedRuns.save(anchor);
        }
        seedRuns.save(new SeedRun(marker, now));
        log.info("日期刷新「{}」完成", refreshKey);
        return true;
    }
}
