// 总览以单独查询读取当前库总数、最新提交和该轮明细。无历史与依赖失败分别呈现。
import { ApiError } from '../api/client'
import { Link } from 'react-router'
import { candidate, health, page, run, runDetail } from '../api/contract'
import { useConfig, useRead } from '../api/queries'
import { Badge, Heading, Refresh, Result, time } from '../components/Common'
import { Metrics, StartScan, TaskView, useRegistry } from '../components/Monitoring'
import { Discoveries } from './Runs'
export function Overview() {
  const status = useRead('health', health), config = useConfig(), tasks = useRegistry()
  const candidates = useRead('candidates?size=1', page(candidate))
  const latest = useRead('runs?sort=startedAt-desc&size=1', page(run))
  const newest = latest.data?.items[0]
  const id = newest?.startedAt ? newest.runId : undefined
  const event = useRead('runs/' + encodeURIComponent(id ?? ''), runDetail, !!id)
  return <>
    <Heading title="科研监控总览">
      <div className="actions"><Refresh roots={['candidates','runs','health','config','scans']} /><StartScan /></div>
    </Heading>
    <section className="summary-band">
      <div className="total">
        <h2>累计候选身份</h2>
        <Result query={candidates}>{p => <strong>{p.total.toLocaleString('zh-CN')}</strong>}</Result>
        <Link to="/candidates">浏览资源库 →</Link>
      </div>
      <div className="last-counts">
        <h2>最近一次已提交运行</h2>
        <Result query={latest}>{p => p.items[0]?.startedAt ? <>
          <p className="date">{time(p.items[0].startedAt)} · 按实际启动时间</p>
          <Metrics counts={p.items[0].counts} />
        </> : <p className="notice">{p.total ? '运行事件缺少实际启动时间' : '尚无已提交运行'}</p>}</Result>
      </div>
    </section>
    {tasks.data?.active && <TaskView t={tasks.data.active} />}
    <div className="dashboard-grid">
      <div>
        <section className="panel">
          <div className="section-head">
            <h2>最近科研发现</h2>
            {id && <Link to={'/runs/' + id + '#report'}>阅读简报 →</Link>}
          </div>
          <Result query={latest}>{p => id ? <Result query={event}>{r => <Discoveries event={r.event} onlyNew />}</Result> : <p className="notice">{p.total ? '无法确定最近一次运行。' : '首次提交后可在这里查阅新发现。'}</p>}</Result>
        </section>
      </div>
      <aside>
        <section className="panel padded">
          <h2>服务状态</h2>
          <Result query={status}>{s => <>
            <div className="status-line">后端服务
              <Badge good>{s.status}</Badge>
            </div>
            <div className="status-line">PostgreSQL
              <Badge good>{s.database}</Badge>
            </div>
          </>}</Result>
          {status.isError && <p className="hint">{status.error instanceof ApiError && status.error.status > 0
            ? '后端已响应，PostgreSQL 未就绪。' : '尚无法确认后端和数据库状态。'}</p>}
          <Result query={config}>{c => <div className="status-line">Web 写入
            <Badge good={c.scanEnabled}>{c.scanEnabled ? '已启用' : '已关闭'}</Badge>
          </div>}</Result>
          <Result query={tasks}>{r => <div className="status-line">扫描任务
            <Badge>{r.active ? '执行中' : '空闲'}</Badge>
          </div>}</Result>
        </section>
        <section className="panel padded">
          <h2>监控来源</h2>
          <Result query={config}>{c => <>
            {c.sources.map(s => <div key={s.channel} className="status-line">
              <b>{s.channel}</b>
              <span>{s.maxPages} 页上限</span>
            </div>)}
            <Link to="/settings">查看有效配置 →</Link>
          </>}</Result>
        </section>
      </aside>
    </div>
  </>
}
