-- 先按主键取得本页的组号；子查询只为这些组读取摘要所需的列。
-- 首次建档的标题、DOI 原文作稳定显示值。最近与最早时间分别按 (秒, 纳秒) 整体排序。
SELECT page.g, snap.metadata->>'doi', snap.metadata#>>'{titles,0}',
       (SELECT count(*) FROM source_evidence WHERE g=page.g),
       first_seen.first_sec, first_seen.first_nano, last_seen.last_sec, last_seen.last_nano
FROM (SELECT g FROM candidate_group ORDER BY g LIMIT ? OFFSET ?) page
LEFT JOIN metadata_snapshot snap ON snap.g=page.g AND snap.s=0 AND snap.n=0
LEFT JOIN LATERAL (SELECT first_sec, first_nano FROM observation_period WHERE g=page.g
                   ORDER BY first_sec, first_nano LIMIT 1) first_seen ON true
LEFT JOIN LATERAL (SELECT last_sec, last_nano FROM observation_period WHERE g=page.g
                   ORDER BY last_sec DESC, last_nano DESC LIMIT 1) last_seen ON true
ORDER BY page.g
