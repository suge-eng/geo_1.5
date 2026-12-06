package com.geo.service;

import com.geo.entity.TaskResult;
import com.geo.mapper.TaskResultMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 任务池核心机制集成测试。
 *
 * 为什么必须用 Testcontainers 起真实 MySQL：
 * 任务认领依赖 MySQL 8 的 FOR UPDATE SKIP LOCKED，H2 不支持该语法，
 * 用内存数据库测等于没测。
 */
@SpringBootTest(
        classes = RpaWorkerDispatcherServiceTest.TestConfig.class,
        properties = {
                "geo.rpa.worker.lease-seconds=1",
                "spring.datasource.hikari.maximum-pool-size=16"
        })
@Testcontainers(disabledWithoutDocker = true)
class RpaWorkerDispatcherServiceTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("geo_backend")
            .withUsername("geo")
            .withPassword("geo123")
            .withInitScript("db/schema.sql");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @MapperScan("com.geo.mapper")
    @Import(RpaWorkerDispatcherService.class)
    static class TestConfig {
    }

    @Autowired
    private RpaWorkerDispatcherService dispatcher;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM task_result");
        jdbc.update("DELETE FROM task");
        jdbc.update("INSERT INTO task (id, task_no, status) VALUES (1, 'T-1', 'PROCESSING')");
    }

    @Test
    @DisplayName("10 个 worker 并发认领 100 个单元：不重复、不丢失")
    void concurrentWorkersClaimEachUnitExactlyOnce() throws Exception {
        int units = 100;
        int workers = 10;
        int perWorker = units / workers;

        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < units; i++) {
            rows.add(new Object[]{1L, "T-1", "doubao", "问题-" + i});
        }
        jdbc.batchUpdate(
                "INSERT INTO task_result (task_id, task_no, ai_platform, question_text, status) " +
                        "VALUES (?, ?, ?, ?, 'PENDING')",
                rows);

        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<Long>>> futures = new ArrayList<>();

        for (int w = 0; w < workers; w++) {
            final int workerIndex = w;
            futures.add(pool.submit(() -> {
                start.await();
                List<Long> claimed = new ArrayList<>();
                for (int i = 0; i < perWorker; i++) {
                    TaskResult unit = null;
                    for (int attempt = 0; attempt < 30 && unit == null; attempt++) {
                        unit = dispatcher.claimUnit("doubao", "worker-" + workerIndex, null);
                        if (unit == null) {
                            Thread.sleep(20);
                        }
                    }
                    assertNotNull(unit, "worker-" + workerIndex + " 第 " + i + " 次认领没有拿到单元");
                    claimed.add(unit.getId());
                }
                return claimed;
            }));
        }

        start.countDown();
        Set<Long> all = new HashSet<>();
        for (Future<List<Long>> future : futures) {
            all.addAll(future.get(60, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        assertEquals(units, all.size(), "认领到的单元数量不对，可能出现了重复或丢失");
        assertEquals(units, count("SELECT COUNT(*) FROM task_result WHERE status='RUNNING'"));
        assertEquals(0, count("SELECT COUNT(*) FROM task_result WHERE status='PENDING'"));
        assertEquals(units, count("SELECT COUNT(*) FROM task_result WHERE status='RUNNING' AND assignee IS NOT NULL"));
        assertTrue(count("SELECT COUNT(DISTINCT assignee) FROM task_result WHERE status='RUNNING'") <= workers);
    }

    @Test
    @DisplayName("租约过期的单元被回收，租约有效的单元不受影响")
    void expiredLeaseIsReturnedToPoolButLiveLeaseIsNot() {
        jdbc.update(
                "INSERT INTO task_result (task_id, task_no, ai_platform, question_text, status, assignee, lease_expires_at, started_at) " +
                        "VALUES (1, 'T-1', 'doubao', 'expired', 'RUNNING', 'dead-worker', ?, ?)",
                LocalDateTime.now().minusMinutes(5), LocalDateTime.now().minusMinutes(10));
        jdbc.update(
                "INSERT INTO task_result (task_id, task_no, ai_platform, question_text, status, assignee, lease_expires_at, started_at) " +
                        "VALUES (1, 'T-1', 'doubao', 'alive', 'RUNNING', 'live-worker', ?, ?)",
                LocalDateTime.now().plusMinutes(10), LocalDateTime.now());

        dispatcher.reclaimExpiredUnits();

        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM task_result WHERE question_text='expired'", String.class));
        assertNull(jdbc.queryForObject(
                "SELECT assignee FROM task_result WHERE question_text='expired'", String.class));
        assertEquals("RUNNING", jdbc.queryForObject(
                "SELECT status FROM task_result WHERE question_text='alive'", String.class));
        assertEquals("live-worker", jdbc.queryForObject(
                "SELECT assignee FROM task_result WHERE question_text='alive'", String.class));
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }
}
