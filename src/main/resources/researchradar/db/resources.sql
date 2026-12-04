-- 每次来源采集拥有一个独立事件。失败事件也保留页证据，但没有观察行。
CREATE TABLE resource_run (
    id uuid PRIMARY KEY,
    source text NOT NULL CHECK (source IN ('GITHUB_REPOSITORY','HF_DATASET')),
    started timestamptz NOT NULL,
    evidence jsonb NOT NULL
);
-- 数字内部键用于工作台详情。业务唯一键始终包含平台。
CREATE TABLE resource_identity (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source text NOT NULL CHECK (source IN ('GITHUB_REPOSITORY','HF_DATASET')),
    stable_id text NOT NULL,
    first_seen timestamptz NOT NULL,
    last_seen timestamptz NOT NULL,
    latest jsonb NOT NULL,
    UNIQUE(source,stable_id)
);
-- 每个来源的一轮观察最多为一个身份生成一行，留下当时的原文及命中原因。
CREATE TABLE resource_observation (
    seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    resource_id bigint NOT NULL REFERENCES resource_identity,
    run_id uuid NOT NULL REFERENCES resource_run,
    seen timestamptz NOT NULL,
    snapshot jsonb NOT NULL,
    matches jsonb NOT NULL,
    changes jsonb NOT NULL,
    UNIQUE(resource_id,run_id)
);
CREATE INDEX ON resource_observation(resource_id,seq DESC);
CREATE INDEX ON resource_run(started DESC,id);
