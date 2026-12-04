-- 模型 10 追加统一任务账本。来源进度和结果在同一行原子替换，旧来源事件与业务历史独立保留。
CREATE TABLE scan_console_task (
    id uuid PRIMARY KEY,
    trigger_kind text NOT NULL CHECK (trigger_kind IN ('WEB_MANUAL', 'CLI_MANUAL')),
    accepted_at timestamptz NOT NULL,
    started_at timestamptz,
    ended_at timestamptz,
    plan jsonb NOT NULL CHECK (jsonb_typeof(plan) = 'object'),
    steps jsonb NOT NULL CHECK (jsonb_typeof(steps) = 'array' AND jsonb_array_length(steps) BETWEEN 1 AND 5)
);
CREATE INDEX scan_console_recent ON scan_console_task (accepted_at DESC, id DESC);
