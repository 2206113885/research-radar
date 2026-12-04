-- JDBC 在新建的项目 schema 中一次执行全部 DDL。格式号属于关系模型，和文件的版本号独立。
CREATE TABLE migration_state (
    singleton boolean PRIMARY KEY CHECK (singleton),
    format_version integer NOT NULL CHECK (format_version = 11),
    imported boolean NOT NULL
);
INSERT INTO migration_state VALUES (true, 11, false);

-- g、s、n、p 分别是候选、组内来源、来源内快照与时期的零基位置。
-- identity 存储带 kind 的小对象，DOI 键由 Java 领域层按 ASCII 规则计算。
CREATE TABLE candidate_group (
    g integer PRIMARY KEY CHECK (g >= 0),
    identity jsonb NOT NULL UNIQUE CHECK (jsonb_typeof(identity) = 'object')
);
CREATE TABLE source_evidence (
    g integer REFERENCES candidate_group NOT NULL,
    s integer NOT NULL CHECK (s >= 0),
    channel text COLLATE "C" NOT NULL,
    raw_id text COLLATE "C" NOT NULL,
    PRIMARY KEY (g, s), UNIQUE (g, channel, raw_id)
);
-- 元数据中的数组保留顺序。created 以完整 ISO 字符串保存在快照内。
CREATE TABLE metadata_snapshot (
    g integer NOT NULL, s integer NOT NULL, n integer CHECK (n >= 0),
    metadata jsonb NOT NULL CHECK (jsonb_typeof(metadata) = 'object'),
    PRIMARY KEY (g, s, n), FOREIGN KEY (g, s) REFERENCES source_evidence
);
-- 分列 epoch 秒与纳秒；行值比较先比秒再比小数，兼容负秒与完整 Java Instant 范围。
CREATE TABLE observation_period (
    g integer NOT NULL, s integer NOT NULL, p integer CHECK (p >= 0),
    first_sec bigint NOT NULL, first_nano integer NOT NULL CHECK (first_nano BETWEEN 0 AND 999999999),
    last_sec bigint NOT NULL, last_nano integer NOT NULL CHECK (last_nano BETWEEN 0 AND 999999999),
    CHECK ((first_sec, first_nano) <= (last_sec, last_nano)),
    PRIMARY KEY (g, s, p), FOREIGN KEY (g, s) REFERENCES source_evidence
);
-- 两个复合外键共用 g、s，防止时期引用另一来源的快照。领域规定引用按编号递增。
CREATE TABLE period_snapshot (
    g integer NOT NULL, s integer NOT NULL, p integer NOT NULL, n integer NOT NULL,
    PRIMARY KEY (g, s, p, n),
    FOREIGN KEY (g, s, p) REFERENCES observation_period,
    FOREIGN KEY (g, s, n) REFERENCES metadata_snapshot
);
-- 声明独立于是否推荐。一个来源能声明多个身份，其中任一个都可能尚未建组。
CREATE TABLE source_claim (
    c integer PRIMARY KEY CHECK (c >= 0),
    channel text COLLATE "C" NOT NULL, raw_id text COLLATE "C" NOT NULL,
    UNIQUE (channel, raw_id)
);
CREATE TABLE claim_identity (
    c integer NOT NULL REFERENCES source_claim, k integer CHECK (k >= 0),
    identity jsonb NOT NULL CHECK (jsonb_typeof(identity) = 'object'),
    PRIMARY KEY (c, k), UNIQUE (c, identity)
);
-- 六字段均为原文，出版日期与链接也沿用旧文件拼写。缺少的平台事实仍然未知。
CREATE TABLE legacy_record (
    l integer PRIMARY KEY CHECK (l >= 0),
    source text COLLATE "C" NOT NULL, id text COLLATE "C" NOT NULL,
    title text NOT NULL, description text NOT NULL, publication_date text NOT NULL, link text NOT NULL,
    UNIQUE (source, id)
);
