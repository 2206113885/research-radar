-- 模型 9 只追加科研评价历史。证据快照用 TEXT 保留实际发送的 UTF-8 序列。
CREATE TABLE research_evaluation (
    id uuid PRIMARY KEY,
    owner_key text NOT NULL,
    resource_version text NOT NULL,
    evidence_text text NOT NULL,
    evidence_hash text NOT NULL CHECK (evidence_hash ~ '^[0-9a-f]{64}$'),
    provider text NOT NULL,
    recipient text NOT NULL,
    requested_model text NOT NULL,
    actual_model text,
    template text NOT NULL,
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    ended_at timestamptz CHECK (ended_at >= started_at),
    status text NOT NULL CHECK (status IN ('pending','validated','invalid','failed')),
    requests integer CHECK (requests BETWEEN 0 AND 1),
    elapsed_ms bigint CHECK (elapsed_ms >= 0),
    diagnostic text,
    terminal text,
    usage jsonb,
    result text,
    CHECK ((status = 'validated') = (result IS NOT NULL)),
    CHECK ((status = 'pending') = (ended_at IS NULL))
);
CREATE INDEX research_evaluation_recent ON research_evaluation(started_at DESC,id);
CREATE INDEX research_evaluation_owner ON research_evaluation(owner_key,started_at DESC,id);
