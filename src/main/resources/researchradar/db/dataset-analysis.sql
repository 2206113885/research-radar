-- 清单与 Viewer 保存完整成功或有限证据；仅按内部资源身份查阅。
CREATE TABLE data_inspection (
    id uuid PRIMARY KEY,
    owner_key text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('manifest','viewer')),
    created_at timestamptz NOT NULL,
    payload text NOT NULL,
    UNIQUE (owner_key,id)
);
CREATE INDEX ON data_inspection(owner_key,kind,created_at DESC,id);

-- 文件仅登记私有缓存键与校验信息。复合外键防止将别的资源的清单绑定给本文件。
CREATE TABLE data_file (
    id uuid PRIMARY KEY,
    owner_key text NOT NULL,
    inspection_id uuid,
    created_at timestamptz NOT NULL,
    sha256 text NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    payload text NOT NULL,
    FOREIGN KEY (owner_key,inspection_id) REFERENCES data_inspection(owner_key,id),
    UNIQUE (owner_key,id)
);
CREATE INDEX ON data_file(owner_key,created_at DESC,id);

-- 每次分析保存单独的开始、结束与口径，由真实文件登记提供身份、版本和哈希。
CREATE TABLE data_profile (
    id uuid PRIMARY KEY,
    owner_key text NOT NULL,
    file_id uuid NOT NULL,
    started_at timestamptz NOT NULL,
    finished_at timestamptz NOT NULL CHECK (finished_at >= started_at),
    status text NOT NULL CHECK (status IN ('complete','limited','failed')),
    payload text NOT NULL,
    FOREIGN KEY (owner_key,file_id) REFERENCES data_file(owner_key,id)
);
CREATE INDEX ON data_profile(owner_key,finished_at DESC,id);
