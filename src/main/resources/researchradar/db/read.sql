-- 一个 SELECT 取得同一 MVCC 快照。各层聚合显式排序，避免行连接产生快照与时期的笛卡尔积。
-- 只在此处临时重组领域 JSON。Java 将秒和纳秒转换回完整 Instant，再走文件格式的严格检查。
WITH snapshots AS (
    SELECT g, s, jsonb_agg(metadata ORDER BY n) AS items FROM metadata_snapshot GROUP BY g, s
), refs AS (
    SELECT g, s, p, jsonb_agg(n ORDER BY n) AS items FROM period_snapshot GROUP BY g, s, p
), periods AS (
    SELECT g, s, jsonb_agg(jsonb_build_object(
        'firstSeen', jsonb_build_array(first_sec, first_nano),
        'lastSeen', jsonb_build_array(last_sec, last_nano),
        'snapshots', refs.items) ORDER BY p) AS items
    FROM observation_period LEFT JOIN refs USING (g, s, p) GROUP BY g, s
), sources AS (
    SELECT g, jsonb_agg(jsonb_build_object(
        'local', jsonb_build_object('kind','local','channel',channel,'id',raw_id),
        'snapshots', snapshots.items, 'periods', periods.items) ORDER BY s) AS items
    FROM source_evidence LEFT JOIN snapshots USING (g, s) LEFT JOIN periods USING (g, s) GROUP BY g
), targets AS (
    SELECT c, jsonb_agg(identity ORDER BY k) AS items FROM claim_identity GROUP BY c
)
SELECT jsonb_build_object('schemaVersion', 2,
    'candidates', COALESCE((SELECT jsonb_agg(jsonb_build_object(
        'identity',identity,'sources',sources.items) ORDER BY g)
        FROM candidate_group LEFT JOIN sources USING (g)), '[]'),
    'claims', COALESCE((SELECT jsonb_agg(jsonb_build_object(
        'local',jsonb_build_object('kind','local','channel',channel,'id',raw_id),
        'identities',targets.items) ORDER BY c)
        FROM source_claim LEFT JOIN targets USING (c)), '[]'),
    'legacy', COALESCE((SELECT jsonb_agg(jsonb_build_object(
        'source',source,'id',id,'title',title,'description',description,
        'publicationDate',publication_date,'link',link) ORDER BY l) FROM legacy_record), '[]')
),
-- 主键已保证位置非负且唯一，因此每个非空父组恰有 max+1 行即等价于零基无缺口。
-- 用同一 SELECT 的快照检查物理位置。period_snapshot.n 是引用值，可只引用第 2 号快照。
(SELECT layer FROM (
    SELECT 'candidate_group.g' AS layer FROM candidate_group HAVING count(*) <> max(g)::bigint + 1
    UNION ALL
    SELECT 'source_evidence.s' AS layer FROM source_evidence GROUP BY g HAVING count(*) <> max(s)::bigint + 1
    UNION ALL
    SELECT 'metadata_snapshot.n' AS layer FROM metadata_snapshot GROUP BY g,s HAVING count(*) <> max(n)::bigint + 1
    UNION ALL
    SELECT 'observation_period.p' AS layer FROM observation_period GROUP BY g,s HAVING count(*) <> max(p)::bigint + 1
    UNION ALL
    SELECT 'source_claim.c' AS layer FROM source_claim HAVING count(*) <> max(c)::bigint + 1
    UNION ALL
    SELECT 'claim_identity.k' AS layer FROM claim_identity GROUP BY c HAVING count(*) <> max(k)::bigint + 1
    UNION ALL
    SELECT 'legacy_record.l' AS layer FROM legacy_record HAVING count(*) <> max(l)::bigint + 1
) AS gaps LIMIT 1) AS invalid_position
