-- 列表与计数共用这个 CTE。两个绑定值依次为渠道和短语，空串表示省略。
WITH eligible AS (
    SELECT g.g
    FROM candidate_group g
    CROSS JOIN (SELECT CAST(? AS text) AS channel,
                       lower(CAST(? AS text) COLLATE "default") COLLATE "C" AS phrase) arg
    WHERE (arg.channel = '' AND arg.phrase = '') OR EXISTS (
        SELECT 1 FROM source_evidence src
        WHERE src.g=g.g AND (arg.channel='' OR src.channel=arg.channel)
          AND (arg.phrase='' OR EXISTS (
              SELECT 1 FROM period_snapshot ref
              JOIN metadata_snapshot snap USING (g,s,n)
              WHERE ref.g=src.g AND ref.s=src.s
                AND ref.p=(SELECT p FROM observation_period WHERE g=src.g AND s=src.s
                           ORDER BY p DESC LIMIT 1)
                AND EXISTS (
                    -- 每段都是独立的行，strpos 按字面比较，标点没有模式含义。
                    SELECT 1 FROM (
                        SELECT snap.metadata->>'doi' AS body
                        UNION ALL SELECT jsonb_array_elements_text(snap.metadata->'titles')
                        UNION ALL SELECT jsonb_array_elements_text(snap.metadata->'descriptions')
                    ) segment
                    WHERE strpos(lower(segment.body COLLATE "default") COLLATE "C", arg.phrase)>0
                )
          ))
    )
)
