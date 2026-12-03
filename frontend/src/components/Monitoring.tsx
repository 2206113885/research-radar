// 页面共享工作台的任务列表订阅；接纳按钮不自动重发，终态由实际状态响应确定。
import { Link, useOutletContext } from 'react-router'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { accepted, type Task, type Collections, type Counts } from '../api/contract'
import { ApiError, request } from '../api/client'
import { useConfig, type useTasks } from '../api/queries'
import { Badge, Fields, Problem, time, value } from './Common'
export const useRegistry = () => useOutletContext<ReturnType<typeof useTasks>>()
export const states: Record<string, string> = { ACCEPTED: '已接纳', RUNNING: '执行中', SUCCEEDED: '已完成', FAILED: '失败', PARTIAL: '部分成功', COMMIT_UNKNOWN: '提交待核对' }
const stages: Record<string, string> = {
  ACCEPTANCE: '接纳任务',
  PRECONDITION: '数据库前置检查',
  CONFIGURATION: '配置加载',
  COLLECTION: '双源采集',
  STORAGE: '历史提交',
  CLEANUP: '提交后清理',
  REPORT: '科研简报发布',
  LOG: '运行日志发布',
  COMPLETE: '完成'
}
export const metrics = [
  ['added', '新增身份'],
  ['duplicates', '历史重复'],
  ['changed', '证据变化'],
  ['trackedConfirmed', '跟踪确认'],
  ['trackedChanged', '跟踪变化']
] as const
export function Metrics({ counts }: { counts: Counts | null }) {
  return <dl className="metrics">{metrics.map(([k, label]) => <div key={k}>
    <dt>{label}</dt>
    <dd>{value(counts?.[k])}</dd>
  </div>)}</dl>
}
export function StartScan() {
  const client = useQueryClient(), list = useRegistry(), config = useConfig()
  const start = useMutation({
    mutationFn: () => request('scans', accepted, { method: 'POST', status: 202 }),
    retry: false,
    onSettled: () => client.invalidateQueries({ queryKey: ['scans', 'list'] })
  })
  const disabled = !config.isSuccess || !config.data.scanEnabled || !list.isSuccess || !!list.data.active || start.isPending
  return <div>
    <button className="primary" disabled={disabled} onClick={() => start.mutate()}>发起扫描</button>
    {config.isSuccess && !config.data.scanEnabled && <p className="hint">写入已关闭。启动 Web JAR 时加入 --radar.web.scan-enabled=true 可启用。</p>}
    {config.error && <Problem error={config.error} />}
    {start.isError && <Problem error={start.error} />}
    {start.error instanceof ApiError && start.error.code === 'SCAN_ACTIVE' && <p>请查看正在执行的任务。</p>}
    {start.error instanceof ApiError && start.error.status === 0 && <div className="actions">
      <Link to="/scans">核对现有任务</Link><Link to="/runs">核对运行记录</Link>
    </div>}
    {start.isSuccess && <p role="status">任务已接纳 ·
      <Link to={'/scans?task=' + encodeURIComponent(start.data.runId)}>查看任务</Link>
    </p>}
  </div>
}
export function Sources({ sources }: { sources: Collections }) {
  return <div className="source-grid">{Object.entries(sources).map(([name, s]) => <section className="source" key={name}>
    <div className="row-top">
      <h3>{name}</h3>
      <Badge good={s.status === '成功'}>{s.status}</Badge>
    </div>
    {s.status === '采集中' || s.status === '未执行' ? <p className="hint">等待完整来源批次</p> : <>
      <div className="source-numbers">{[['逻辑页', s.pages], ['请求', s.attempts], ['重试', s.retries], ['有效记录', s.valid]].map(([l, n]) => <div key={l}>
        <b>{n}</b>
        <small>{l}</small>
      </div>)}</div>
      <p className="hint">已核验 {s.received} 条原始记录</p>
    </>}
    {s.coverage && <p className="hint">
      {s.coverage.status} ·
      {s.coverage.reason}
      <br />候选覆盖
      {s.coverage.ratio} · 平台总数
      {s.coverage.platformTotal} · 不同 ID
      {s.coverage.distinctIds}
    </p>}
    {s.error && <p role="alert">{s.error}</p>}
  </section>)}</div>
}
export function TaskView({ t }: { t: Task }) {
  return <section className="panel padded">
    <div className="section-head flush">
      <h2>
        {states[t.state] ?? '未知状态'}
        <small>{t.state}</small>
      </h2>
      <Badge>{stages[t.stage] ?? t.stage}</Badge>
    </div>
    <p className="mono">{t.runId}</p>
    <Fields rows={[
      ['开始', time(t.startedAt)],
      ['结束', t.endedAt ? time(t.endedAt) : '尚无结束时间'],
      ['历史', t.historyStatus],
      ['简报', t.reportStatus],
      ['日志', t.logStatus]
    ]} />
    {t.state === 'PARTIAL' && <p className="notice">科研历史已提交，后续发布步骤出现问题。</p>}
    {t.state === 'COMMIT_UNKNOWN' && <p className="notice">提交结果待确认，请用原 Run ID 核对数据库运行事件。</p>}
    {(t.historyStatus === '已提交' || t.state === 'COMMIT_UNKNOWN') && <Link to={'/runs/' + encodeURIComponent(t.runId)}>查阅运行事件</Link>}
    {t.counts && <Metrics counts={t.counts} />}
    <Sources sources={t.sources} />
  </section>
}
