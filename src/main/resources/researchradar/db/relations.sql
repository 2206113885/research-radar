-- 一行是一条有方向、带来源的声明。散列索引避免将任意长度的原文放进 B-tree。
CREATE TABLE relation_edge (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    fingerprint text NOT NULL UNIQUE CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    source_key text NOT NULL,
    target_key text,
    evidence jsonb NOT NULL CHECK (jsonb_typeof(evidence) = 'object'),
    extracted_at timestamptz NOT NULL
);
CREATE INDEX ON relation_edge(source_key,id DESC);
CREATE INDEX ON relation_edge(target_key,id DESC);

-- 每次主动操作写一行事件。多次核验保留历次结果；状态投影可读取最近一行。
CREATE TABLE relation_event (
    id uuid PRIMARY KEY,
    action text NOT NULL CHECK (action IN ('extract','verify','enrich','literature')),
    source_key text NOT NULL,
    edge_id bigint REFERENCES relation_edge,
    finished_at timestamptz NOT NULL,
    result jsonb NOT NULL CHECK (jsonb_typeof(result) = 'object'),
    CHECK ((action = 'verify') = (edge_id IS NOT NULL))
);
CREATE INDEX ON relation_event(edge_id,finished_at DESC,id);
CREATE INDEX ON relation_event(source_key,action,finished_at DESC,id);
