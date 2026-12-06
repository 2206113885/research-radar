// 总览以单独查询读取当前库总数、最新提交和该轮明细。无历史与依赖失败分别呈现。
import { ApiError } from '../api/client'
import { Link } from 'react-router'
import { candidate, health, page, run, runDetail } from '../api/contract'
import { num, shape } from '../api/decode'
import { useConfig, useRead } from '../api/queries'
import { Badge, Heading, Refresh, Result, time } from '../components/Common'
import { StartScan } from '../components/Monitoring'
import { Discoveries } from './Runs'
import { activeScan, scanStates, useScanHistory } from './ScanConsole'
export function Overview() {
  const status = useRead('health', health), config = useConfig()
  const candidates = useRead('candidates?size=1', page(candidate))
  const latest = useRead('runs?sort=startedAt-desc&size=1', page(run))
  const newest = latest.data?.items[0]
  const id = newest?.startedAt ? newest.runId : undefined
  const event = useRead('runs/' + encodeURIComponent(id ?? ''), runDetail, !!id)
  const paperCount = useRead('papers?size=1', shape({total:num}))
  const repoCount = useRead('resources?size=1', shape({total:num}))
  const recentScan = useScanHistory()
  const lastScan = recentScan.data?.items[0]
  const discoveries=lastScan?.steps.flatMap(step=>step.result?.items??[]).filter(item=>item.kind==='新增')??[]
  return <>
    <Heading title="科研工作台">
      <Link className="button primary-action" to="/scan-console">开始资源发现</Link>
    </Heading>
    <nav className="home-actions" aria-label="研究入口">
      <Link to="/library"><strong>查阅科研资料</strong><span>{paperCount.data?.total ?? '—'} 篇论文 · {repoCount.data?.total ?? '—'} 个仓库</span></Link>
      <Link to="/research"><strong>查看研究机会</strong><span>复查评价报告与证据</span></Link>
      <Link to="/my-research?tab=projects"><strong>继续研究项目</strong><span>打开收藏、资料与验证事项</span></Link>
    </nav>
    <section className="summary-band">
      <div className="total">
        <h2>累计候选身份</h2>
        <Result query={candidates}>{p => <strong>{p.total.toLocaleString('zh-CN')}</strong>}</Result>
        <Link to="/candidates">浏览资源库 →</Link>
      </div>
      <div className="last-counts">
        <h2>最近自主扫描</h2>
        <Result query={recentScan}>{p=>p.items[0]?<div className="home-scan">
          <Link to={'/scan-console?task='+p.items[0].id}>{scanStates[p.items[0].state]??p.items[0].state} →</Link>
          <p>{p.items[0].steps.map(step=>step.label+' · '+(scanStates[step.state]??step.state)).join('　')}</p>
          <small>{time(p.items[0].acceptedAt)}</small>
        </div>:<p className="hint">还没有自主扫描。可以先预览来源和时间窗口。</p>}</Result>
      </div>
    </section>
    <div className="dashboard-grid">
      <div>
        <section className="panel">
          <div className="section-head">
            <h2>最近科研发现</h2>
            {lastScan ? <Link to={'/scan-console?task='+lastScan.id}>查看本轮各来源 →</Link>
              : id && <Link to={'/runs/' + id + '#report'}>阅读简报 →</Link>}
          </div>
          {lastScan?<>{discoveries.length?<ul>{discoveries.slice(0,8).map((item,index)=><li key={index}>
            {item.link&&/^\/(?:resources|candidates|papers)\/[a-z0-9.~/-]+$/i.test(item.link)
              ? <Link to={item.link}>{item.identity} · {item.summary}</Link>:item.identity+' · '+item.summary}</li>)}</ul>
            :<p>{activeScan(lastScan)?'本轮正在采集，提交后显示新发现。':'本轮暂无可展示的新发现，详情可核对覆盖和重复记录。'}</p>}</>
            : <Result query={latest}>{p => id ? <Result query={event}>{r => <Discoveries event={r.event} onlyNew />}</Result>
              : <p className="notice">{p.total ? '无法确定最近一次运行。' : '尚无已提交运行'}</p>}</Result>}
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
          <Result query={recentScan}>{r => <div className="status-line">自主扫描
            <Badge>{r.items.some(activeScan) ? '执行中' : '空闲'}</Badge>
          </div>}</Result>
        </section>
        <section className="panel padded">
          <h2>采集记录</h2>
          {lastScan && <p><Link to={'/scan-console?task='+lastScan.id}>查看最近自主扫描</Link>
            <br/><small>{time(lastScan.acceptedAt)}</small></p>}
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
    <details className="legacy-tools"><summary>旧版采集入口</summary><Link to="/scans">扫描任务</Link>
      <Refresh roots={['candidates','runs','health','config','scans','scan-console']}/><StartScan/>
    </details>
  </>
}
