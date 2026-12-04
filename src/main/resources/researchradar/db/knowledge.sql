-- 模型 11。收藏与项目通过同一引用目录共享资料标识。目录只保存可回查的键和导航摘要。
CREATE TABLE kb_target (
    id uuid PRIMARY KEY,
    kind text NOT NULL CHECK (kind IN ('PAPER','PAPER_VERSION','CANDIDATE','SNAPSHOT','RESOURCE','OBSERVATION','PAPER_ANALYSIS','DATA_FILE','EDA','EVALUATION')),
    target_key text NOT NULL,
    title text NOT NULL,
    source text NOT NULL,
    href text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    paper_ref text GENERATED ALWAYS AS (CASE WHEN kind IN ('PAPER','PAPER_VERSION') THEN split_part(target_key,':',1) END) STORED REFERENCES paper,
    paper_v integer GENERATED ALWAYS AS (CASE WHEN kind='PAPER_VERSION' THEN split_part(target_key,':',2)::integer END) STORED,
    candidate_ref integer GENERATED ALWAYS AS (CASE WHEN kind IN ('CANDIDATE','SNAPSHOT') THEN split_part(target_key,':',1)::integer END) STORED REFERENCES candidate_group,
    snapshot_s integer GENERATED ALWAYS AS (CASE WHEN kind='SNAPSHOT' THEN split_part(target_key,':',2)::integer END) STORED,
    snapshot_n integer GENERATED ALWAYS AS (CASE WHEN kind='SNAPSHOT' THEN split_part(target_key,':',3)::integer END) STORED,
    resource_ref bigint GENERATED ALWAYS AS (CASE WHEN kind IN ('RESOURCE','OBSERVATION') THEN split_part(target_key,':',1)::bigint END) STORED REFERENCES resource_identity,
    observation_ref bigint GENERATED ALWAYS AS (CASE WHEN kind='OBSERVATION' THEN split_part(target_key,':',2)::bigint END) STORED REFERENCES resource_observation,
    analysis_ref uuid GENERATED ALWAYS AS (CASE WHEN kind='PAPER_ANALYSIS' THEN target_key::uuid END) STORED REFERENCES paper_analysis,
    file_ref uuid GENERATED ALWAYS AS (CASE WHEN kind='DATA_FILE' THEN target_key::uuid END) STORED REFERENCES data_file,
    eda_ref uuid GENERATED ALWAYS AS (CASE WHEN kind='EDA' THEN target_key::uuid END) STORED REFERENCES data_profile,
    evaluation_ref uuid GENERATED ALWAYS AS (CASE WHEN kind='EVALUATION' THEN target_key::uuid END) STORED REFERENCES research_evaluation,
    FOREIGN KEY(paper_ref,paper_v) REFERENCES paper_version,
    FOREIGN KEY(candidate_ref,snapshot_s,snapshot_n) REFERENCES metadata_snapshot,
    UNIQUE(kind,target_key)
);
CREATE TABLE kb_favorite (
    id uuid PRIMARY KEY REFERENCES kb_target,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE kb_tag (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 60),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE UNIQUE INDEX kb_tag_name ON kb_tag(lower(name));
CREATE TABLE kb_favorite_tag (
    favorite uuid REFERENCES kb_favorite ON DELETE CASCADE,
    tag uuid REFERENCES kb_tag ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(favorite,tag)
);
CREATE INDEX kb_favorite_tag_reverse ON kb_favorite_tag(tag,favorite);

CREATE TABLE kb_project (
    id uuid PRIMARY KEY,
    title text NOT NULL CHECK (char_length(title) BETWEEN 1 AND 160),
    goal text NOT NULL,
    status text NOT NULL CHECK (char_length(status) BETWEEN 1 AND 60),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE kb_project_target (
    project uuid REFERENCES kb_project ON DELETE CASCADE,
    target uuid REFERENCES kb_target,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(project,target)
);

-- 评价 UUID 和零基位置是原机会身份。保存版本与散列用于独立复核，用户字段另列。
CREATE TABLE kb_opportunity (
    id uuid PRIMARY KEY,
    evaluation uuid NOT NULL REFERENCES research_evaluation,
    position integer NOT NULL CHECK(position BETWEEN 0 AND 2),
    model text NOT NULL,
    evidence_hash text NOT NULL CHECK(evidence_hash ~ '^[a-f0-9]{64}$'),
    title text NOT NULL CHECK(char_length(title) BETWEEN 1 AND 160),
    judgment text NOT NULL DEFAULT '',
    plan text NOT NULL DEFAULT '',
    status text NOT NULL CHECK(status IN ('待评估','调研中','准备实验','研究中','暂缓','放弃','已完成')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE(evaluation,position)
);
CREATE TABLE kb_status_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    opportunity uuid NOT NULL REFERENCES kb_opportunity,
    previous text NOT NULL,
    current text NOT NULL,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX kb_status_history ON kb_status_event(opportunity,id DESC);

-- 笔记与验证事项共享正文和可选父对象。删除项目后保留个人文本为独立记录。
CREATE TABLE kb_note (
    id uuid PRIMARY KEY,
    target uuid REFERENCES kb_target,
    project uuid REFERENCES kb_project ON DELETE SET NULL,
    opportunity uuid REFERENCES kb_opportunity,
    kind text NOT NULL CHECK(kind IN ('NOTE','TASK')),
    title text NOT NULL CHECK(char_length(title) BETWEEN 1 AND 160),
    body text NOT NULL,
    completed boolean NOT NULL CHECK(kind='TASK' OR NOT completed),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK(num_nonnulls(target,project,opportunity) <= 1)
);
CREATE INDEX kb_favorite_recent ON kb_favorite(created_at DESC,id);
CREATE INDEX kb_projects_recent ON kb_project(updated_at DESC,id);
CREATE INDEX kb_opportunities_recent ON kb_opportunity(updated_at DESC,id);
CREATE INDEX kb_notes_recent ON kb_note(updated_at DESC,id);
CREATE INDEX kb_notes_project ON kb_note(project) WHERE project IS NOT NULL;
CREATE INDEX kb_notes_opportunity ON kb_note(opportunity) WHERE opportunity IS NOT NULL;
CREATE INDEX kb_notes_target ON kb_note(target) WHERE target IS NOT NULL;
