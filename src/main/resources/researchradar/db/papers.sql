-- 每篇论文的一行身份记录保存本机发现时钟。版本主键允许同一身份积累多份预印本。
CREATE TABLE paper (
    base_id text PRIMARY KEY,
    first_seen timestamptz NOT NULL,
    last_seen timestamptz NOT NULL CHECK (last_seen >= first_seen)
);
CREATE TABLE paper_version (
    base_id text NOT NULL REFERENCES paper,
    version integer NOT NULL CHECK (version > 0),
    metadata jsonb NOT NULL CHECK (jsonb_typeof(metadata) = 'object'),
    PRIMARY KEY (base_id, version)
);
-- 一次成功扫描的证据随版本提交；失败扫描另开事务只保存证据。
CREATE TABLE paper_run (
    id uuid PRIMARY KEY,
    started_at timestamptz NOT NULL,
    evidence jsonb NOT NULL
);
