-- 每消息延迟聚合查询（T-M 046 列配套验收件；只读，可反复跑）
-- 口径：助手消息（message_role=3）、未删除、duration_ms 非空（046 上线后新产生的行）。
-- 用法：psql 任连本地/生产（共库同一份），或经 postgres MCP 执行。
-- 注意：046 应用前的存量行 duration_ms 为 NULL，聚合只反映上线后的回答。

-- 1) 按角色：p50/p95（秒）——观察单角色（如人事助手）治理前后
SELECT c.title                                   AS character_title,
       count(*)                                  AS answers,
       round(avg(m.duration_ms) / 1000.0, 1)     AS avg_s,
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY m.duration_ms)) / 1000.0, 1)  AS p50_s,
       round((percentile_cont(0.95) WITHIN GROUP (ORDER BY m.duration_ms)) / 1000.0, 1) AS p95_s
FROM adi_character_message m
JOIN adi_character c ON c.id = m.character_id
WHERE m.message_role = 3
  AND m.is_deleted = false
  AND m.duration_ms IS NOT NULL
  AND m.create_time >= now() - interval '14 days'
GROUP BY c.title
ORDER BY p95_s DESC;

-- 2) 按模型：p50/p95（秒）——T7 思考开关前后对比的主视图（gpt-5.6-terra 关思考前后）
SELECT am.name                                   AS model_name,
       count(*)                                  AS answers,
       round(avg(m.duration_ms) / 1000.0, 1)     AS avg_s,
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY m.duration_ms)) / 1000.0, 1)  AS p50_s,
       round((percentile_cont(0.95) WITHIN GROUP (ORDER BY m.duration_ms)) / 1000.0, 1) AS p95_s
FROM adi_character_message m
JOIN adi_ai_model am ON am.id = m.ai_model_id
WHERE m.message_role = 3
  AND m.is_deleted = false
  AND m.duration_ms IS NOT NULL
  AND m.create_time >= now() - interval '14 days'
GROUP BY am.name
ORDER BY p95_s DESC;

-- 3) 全站整体：p50/p95（秒）——"整体问答响应速度"的一页纸指标
SELECT count(*)                                  AS answers,
       round(avg(duration_ms) / 1000.0, 1)       AS avg_s,
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY duration_ms)) / 1000.0, 1)  AS p50_s,
       round((percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms)) / 1000.0, 1) AS p95_s
FROM adi_character_message
WHERE message_role = 3
  AND is_deleted = false
  AND duration_ms IS NOT NULL
  AND create_time >= now() - interval '14 days';
