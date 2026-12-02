-- 每次数据库扫描只插入一行。jsonb 保存本轮结果，text 保留 Markdown 原始换行与拼写。
CREATE TABLE scan_run (
    run_id text COLLATE "C" PRIMARY KEY CHECK (run_id ~ '^[0-9A-Za-z+.-]+$'),
    event jsonb NOT NULL CHECK (jsonb_typeof(event) = 'object'),
    markdown text NOT NULL,
    published boolean NOT NULL DEFAULT false
);
-- 发布者只能改变确认标记。即使应用误发 UPDATE，也不能改写已经提交的科研结果。
CREATE FUNCTION protect_scan_run() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '已提交的运行内容不可修改';
END $$;
CREATE TRIGGER immutable_run BEFORE UPDATE OF run_id, event, markdown ON scan_run
    FOR EACH ROW EXECUTE FUNCTION protect_scan_run();
