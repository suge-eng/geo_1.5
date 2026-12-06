-- 压测数据：造 5000 个 PENDING 单元，供 /internal/rpa/worker/assign 认领
-- 用法：
--   Get-Content scripts\load-test\seed-claim-units.sql -Raw | docker exec -i geo4-mysql mysql -uroot -p123456 --default-character-set=utf8mb4 geo_backend

DELETE FROM task_result WHERE task_no = 'LOAD-TEST';
DELETE FROM task WHERE task_no = 'LOAD-TEST';

INSERT INTO task (task_no, status, title)
VALUES ('LOAD-TEST', 'PROCESSING', '认领接口压测任务');

SET @task_id = LAST_INSERT_ID();
SET SESSION cte_max_recursion_depth = 10000;

INSERT INTO task_result (task_id, task_no, ai_platform, question_text, status)
WITH RECURSIVE seq AS (
    SELECT 1 AS n
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 5000
)
SELECT @task_id, 'LOAD-TEST', 'doubao', CONCAT('压测问题-', n), 'PENDING'
FROM seq;

SELECT COUNT(*) AS seeded_units FROM task_result WHERE task_no = 'LOAD-TEST';
