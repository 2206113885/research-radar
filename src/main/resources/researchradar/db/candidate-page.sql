-- 紧接 eligible CTE。先在完整组上取观察时间，再截取请求页；展示字段只为页内组读取。
, ranked AS (
    SELECT e.g, oldest.first_sec, oldest.first_nano, newest.last_sec, newest.last_nano, newest.s, newest.p
    FROM eligible e
    LEFT JOIN LATERAL (
        SELECT first_sec, first_nano FROM observation_period WHERE g=e.g
        ORDER BY first_sec, first_nano LIMIT 1
    ) oldest ON true
    LEFT JOIN LATERAL (
        -- 同一来源时期的观察时刻单调不减。时间相同时先选较小来源号，再选该来源最后一期。
        SELECT last_sec,last_nano,s,p FROM observation_period WHERE g=e.g
        ORDER BY last_sec DESC,last_nano DESC,s,p DESC LIMIT 1
    ) newest ON true
), page AS (
    SELECT * FROM ranked ORDER BY %s LIMIT ? OFFSET ?
)
SELECT ranked.g, initial.metadata->>'doi' AS doi, initial.metadata#>>'{titles,0}' AS title,
       (SELECT count(*) FROM source_evidence WHERE g=ranked.g) AS source_count,
       ARRAY(SELECT DISTINCT channel FROM source_evidence WHERE g=ranked.g ORDER BY channel) AS channels,
       latest.metadata->>'landingPage' AS landing_page,
       ranked.first_sec, ranked.first_nano, ranked.last_sec, ranked.last_nano,
       latest.metadata#>>'{titles,0}' AS latest_title, src.channel, src.raw_id, ranked.s, ranked.p, ref.n
FROM page ranked
LEFT JOIN metadata_snapshot initial ON initial.g=ranked.g AND initial.s=0 AND initial.n=0
LEFT JOIN source_evidence src ON src.g=ranked.g AND src.s=ranked.s
LEFT JOIN LATERAL (
    SELECT n FROM period_snapshot WHERE g=ranked.g AND s=ranked.s AND p=ranked.p ORDER BY n LIMIT 1
) ref ON true
LEFT JOIN metadata_snapshot latest ON latest.g=ranked.g AND latest.s=ranked.s AND latest.n=ref.n
ORDER BY %s
