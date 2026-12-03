-- 一份文件只对应一个已观察版本。空哈希只用于获取或格式校验失败的诊断。
CREATE TABLE paper_fulltext (
    base_id text NOT NULL,
    version integer NOT NULL,
    sha256 text CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    evidence jsonb NOT NULL,
    PRIMARY KEY (base_id,version),
    FOREIGN KEY (base_id,version) REFERENCES paper_version,
    UNIQUE (base_id,version,sha256)
);
-- 引用摘要的复合键保证逐页结果只能属于登记过的那一份 PDF。
CREATE TABLE paper_text_page (
    base_id text NOT NULL,
    version integer NOT NULL,
    sha256 text NOT NULL,
    page integer NOT NULL CHECK (page BETWEEN 1 AND 200),
    body text NOT NULL,
    PRIMARY KEY (base_id,version,page),
    FOREIGN KEY (base_id,version,sha256) REFERENCES paper_fulltext(base_id,version,sha256)
);
