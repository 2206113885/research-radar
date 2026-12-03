-- 每次确认对应新身份。版本外键与 PDF 哈希外键分别约束元数据和全文证据。
CREATE TABLE paper_analysis (
    id uuid PRIMARY KEY,
    base_id text NOT NULL,
    version integer NOT NULL,
    mode text NOT NULL CHECK (mode IN ('abstract','full')),
    requested_model text NOT NULL,
    provider text NOT NULL DEFAULT 'ChatGPT',
    template text NOT NULL,
    started timestamptz NOT NULL,
    ended timestamptz,
    state text NOT NULL,
    pdf text,
    input_text text,
    input_hash text CHECK (input_hash ~ '^[0-9a-f]{64}$'),
    model text,
    usage jsonb,
    claims jsonb,
    FOREIGN KEY (base_id,version) REFERENCES paper_version,
    FOREIGN KEY (base_id,version,pdf) REFERENCES paper_fulltext(base_id,version,sha256)
);
CREATE INDEX paper_analysis_version_time ON paper_analysis(base_id,version,started DESC,id);
