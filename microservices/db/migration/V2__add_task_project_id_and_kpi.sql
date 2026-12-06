-- =====================================================================
-- V2：补齐 task 表中实体类已使用、但建表脚本遗漏的字段
--
-- 背景：
--   Task 实体里的 projectId、kpi 是持久化字段，但旧的 schema.sql 没有这两列，
--   导致任务服务启动时执行 SELECT 报 Unknown column 'project_id'，进程直接退出。
--
-- 注意：
--   V1 已经执行过，不能修改 V1（Flyway 会校验 checksum），所以用 V2 增量迁移。
-- =====================================================================

ALTER TABLE task
    ADD COLUMN project_id VARCHAR(32) NULL COMMENT '所属项目ID' AFTER task_no,
    ADD COLUMN kpi        INT         NULL COMMENT '品牌覆盖率KPI阈值(0-100)' AFTER brand_name,
    ADD KEY idx_task_project_id (project_id);
