// 自主扫描工作台。预览固定查询，确认只发送预览编号。任务详情和历史都来自数据库。
import { useEffect, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { request } from '../api/client'
import { bool, list, nullable, num, shape, str } from '../api/decode'
import { Badge, Fields, Heading, Operation, Problem, Result, time } from '../components/Common'
import { refreshHistory } from '../api/queries'

const sources = {
  ZENODO: ['Zenodo', '/candidates?channel=ZENODO'],
  DATACITE: ['DataCite', '/candidates?channel=DATACITE'],
  ARXIV: ['arXiv', '/papers'],
  GITHUB: ['GitHub', '/resources?source=GITHUB_REPOSITORY'],
  HUGGINGFACE: ['Hugging Face', '/resources?source=HF_DATASET']
} as const

export const scanStates: Record<string, string> = {
  ACCEPTED: '已接纳', RUNNING: '正在执行', COMPLETE: '完成', LIMITED: '有限覆盖',
  PARTIAL: '部分失败', FAILED: '失败', COMMIT_UNKNOWN: '结果待确认', NOT_RUN: '尚未扫描'
}
const states=scanStates

const windowReader = shape({ start: str, end: str })
const strategyReader = shape({
  source: str, label: str, semantics: str, limitation: str, bundled: bool, keywords: list(str),
  keywordFingerprint: str, queries: list(str), pageSize: num, pagesPerQuery: num
})
const planReader = shape({
  window: windowReader, zone: str, strategyVersion: str, depth: str, sources: list(strategyReader)
})
const previewReader = shape({ id: str, expiresAt: str, scanEnabled: bool, plan: planReader })
const resultReader = shape({
  pages: num, attempts: num, received: num, added: nullable(num), repeated: nullable(num), changed: nullable(num),
  history: str, report: str, limits: list(str), requests: list(str), responses: list(str),
  items: list(shape({ identity: str, summary: str, kind: str, link: nullable(str) }))
})
const stepReader = shape({
  source: str, label: str, state: str, startedAt: nullable(str), endedAt: nullable(str),
  runId: nullable(str), result: nullable(resultReader)
})
const taskReader = shape({
  id: str, triggerKind: str, acceptedAt: str, startedAt: nullable(str), endedAt: nullable(str),
  plan: planReader, steps: list(stepReader), state: str
})
const historyReader = shape({ items: list(taskReader), hasNext: bool })
type Plan = ReturnType<typeof planReader>
type Step = ReturnType<typeof stepReader>
type Task = ReturnType<typeof taskReader>

/** 首请求与实际尝试使用 API 生成的原参数，解码仅用于阅读。 */
function Queries({ rows }: { rows: string[] }) {
  return <ol className="scan-queries">{rows.map((row, index) =>
    <li key={index}><code>{Array.from(new URLSearchParams(row), ([k, v]) => k + '=' + v).join(' · ')}</code></li>)}
  </ol>
}

function Strategy({ plan }: { plan: Plan }) {
  return <>
    <Fields rows={[
      ['时区', plan.zone],
      ['UTC 查询区间（含边界）', <>{time(plan.window.start)} 至 {time(plan.window.end)}</>],
      ['处理深度', '仅扫描元数据'],
      ['策略版本', plan.strategyVersion]
    ]} />
    <div className="scan-strategies">{plan.sources.map(source => <article key={source.source} className="scan-strategy">
      <h3>{source.label}</h3>
      <p>{source.semantics} · {source.queries.length} 条查询 · 每查询最多 {source.pagesPerQuery} 页 · 每页 {source.pageSize} 条</p>
      <p>{source.limitation}</p>
      <p><b>生效关键词</b>（{source.bundled ? '内置' : '本地配置'}） {source.keywords.join('、')}</p>
      <details><summary>首请求参数与词表指纹</summary>
        <Queries rows={source.queries} />
        <p className="mono">SHA-256 {source.keywordFingerprint}</p>
      </details>
    </article>)}</div>
  </>
}

function SourceResult({ step, backfill, current }: { step: Step, backfill: () => void, current: boolean }) {
  const result = step.result
  const route = sources[step.source as keyof typeof sources]?.[1]
  const dataset = step.source === 'ZENODO' || step.source === 'DATACITE'
  // 历史只链接到服务生成的同源详情，未知路径仍可按身份阅读。
  const safe = (link: string | null) => link && /^\/((resources|candidates)\/\d+|papers\/[a-z0-9.~_-]+\/\d+)$/i.test(link)
  return <article className="scan-strategy">
    <div className="section-head">
      <h3>{step.label} <Badge good={step.state === 'COMPLETE'}>{step.state === 'ACCEPTED' ? '等待执行' : states[step.state] ?? step.state}</Badge></h3>
      <div className="actions">
        {route && <Link to={route}>资源列表</Link>}
        {!current && step.state !== 'COMPLETE' && <button type="button" onClick={backfill}>补采此来源</button>}
      </div>
    </div>
    {step.startedAt && <p>执行 {time(step.startedAt)} 至 {step.endedAt ? time(step.endedAt) : '结束时间待确认'}</p>}
    {step.runId && <p className="mono">来源运行 {step.runId}
      {dataset && (result?.added != null || step.state === 'COMMIT_UNKNOWN') &&
        <> · <Link to={'/runs/' + step.runId}>核对运行与简报</Link></>}
    </p>}
    {step.state === 'RUNNING' && <p>正在进行平台查询或提交，返回后更新计数。</p>}
    {step.state === 'COMMIT_UNKNOWN' && <p>请按来源运行编号核对原记录。可能已有提交。</p>}
    {result && <>
      <p>请求 {result.attempts} 次 · 页 {result.pages} · 实收 {result.received} 条</p>
      {result.added != null && <p>新增 {result.added} · 重复 {result.repeated} · 变化 {result.changed}（按来源身份）</p>}
      <p>历史 {result.history}{result.report && <> · 简报 {result.report}</>}</p>
      {result.limits.map((note, i) => <p className="hint" key={i}>{note}</p>)}
      {result.limits.some(note=>note.includes('HTTP 429'))&&<p>请等待平台限速恢复，再手动补采此来源。</p>}
      {result.items.length > 0 && <details><summary>新增、重复与变化明细（{result.items.length}）</summary>
        <ul>{result.items.map((item, i) => <li key={i}>
          <b>{item.kind}</b> · {safe(item.link) && item.link
            ? <Link to={item.link}>{item.summary}</Link> : item.summary} · {item.identity}
          {!safe(item.link) && dataset && <>{' · '}<Link to={'/candidates?' + new URLSearchParams({q:item.summary.slice(0,120)})}>在库内查找</Link></>}
        </li>)}</ul>
      </details>}
      {result.requests.length > 0 && <details><summary>实际请求参数</summary>
        <Queries rows={result.requests} />{result.responses.length > 0 && <p>{result.responses.join(' · ')}</p>}
      </details>}
    </>}
  </article>
}

export const activeScan = (task?: Task) => task?.state === 'ACCEPTED' || task?.state === 'RUNNING'
const active=activeScan

/** 全站和控制台共用持久记录。空闲时低频更新，执行时读阶段，失败后退避。 */
export function useScanHistory(page=0) {
  return useQuery({
    queryKey: ['scan-console','history',page],
    queryFn: ({signal})=>request('scan-console?page='+page,historyReader,{signal}),
    refetchInterval:q=>q.state.status==='error'?30000:q.state.data?.items.some(active)?1400:page===0?10000:false
  })
}

/** 界面由预览与持久任务两个操作组成。历史补采只回填，再由用户预览和确认。 */
export function ScanConsole() {
  const [location, navigate] = useSearchParams()
  const [sourcesChosen, setSources] = useState<string[]>(()=>{
    const requested=(location.get('source')??'').split(',').filter(value=>Object.hasOwn(sources,value))
    return requested.length?Array.from(new Set(requested)):['ZENODO','DATACITE']
  })
  const [mode, setMode] = useState('7')
  const [start, setStart] = useState(''), [end, setEnd] = useState('')
  const [zone, setZone] = useState(Intl.DateTimeFormat().resolvedOptions().timeZone)
  const [historyPage, setHistoryPage] = useState(0)
  const form = useRef<HTMLFormElement>(null)
  const cache = useQueryClient()
  const raw = new URLSearchParams({ sources: sourcesChosen.join(',') })
  if (mode === 'dates' || mode === 'utc') {
    raw.set('start', start)
    raw.set('end', end)
    if (mode === 'dates') raw.set('zone', zone)
  } else raw.set('days', mode)
  const args = raw.toString()

  const preview = useMutation({
    mutationFn: async (parameters: string) => ({
      parameters, response: await request('scan-console/preview?' + parameters, previewReader)
    })
  })
  const confirmed = preview.data?.parameters === args ? preview.data.response : undefined
  const launch = useMutation({
    mutationFn: (id: string) => request('scan-console/' + id, shape({ id: str }), { method: 'POST', status: 202 }),
    onSuccess: ({ id }) => {
      preview.reset()
      navigate({ task: id })
      setHistoryPage(0)
    },
    onSettled: () => void cache.invalidateQueries({ queryKey: ['scan-console', 'history'] })
  })
  const history = useScanHistory(historyPage)
  const selected = location.get('task') ?? history.data?.items[0]?.id
  const detail = useQuery({
    queryKey: ['scan-console', 'detail', selected],
    queryFn: ({ signal }) => request('scan-console/' + selected, taskReader, { signal }),
    enabled: !!selected,
    refetchInterval: query => active(query.state.data) ? 950 : false
  })
  const task = detail.data
  const finalId = task && !active(task) ? task.id : undefined
  useEffect(() => {
    if (!finalId) return
    void refreshHistory(cache)
    for (const key of ['papers', 'paper-scans', 'resources', 'resource-scans']) {
      void cache.invalidateQueries({ queryKey: [key] })
    }
    void cache.invalidateQueries({ queryKey: ['scan-console', 'history'] })
  }, [finalId, cache])

  /** 保留原来精确毫秒边界，补采时可以缩小范围或调整来源。 */
  const backfill = (plan: Plan, names: string[]) => {
    setSources(names)
    setMode('utc')
    setStart(plan.window.start)
    setEnd(plan.window.end)
    preview.reset()
    form.current?.focus()
    form.current?.scrollIntoView({ block: 'start' })
  }
  const current = active(task) || history.data?.items.some(active)

  return <>
    <Heading title="自主扫描控制台"><Link to="/scans">查看原双源扫描入口</Link></Heading>
    <form ref={form} tabIndex={-1} className="panel scan-form" onSubmit={event => {
      event.preventDefault()
      launch.reset()
      preview.mutate(args)
    }}>
      <fieldset>
        <legend>采集来源</legend>
        <div className="scan-options">{Object.entries(sources).map(([key, [label]]) =>
          <label key={key}><input type="checkbox" checked={sourcesChosen.includes(key)}
            onChange={e => setSources(e.target.checked ? [...sourcesChosen, key] : sourcesChosen.filter(k => k !== key))} /> {label}</label>
        )}</div>
      </fieldset>
      <fieldset>
        <legend>查询时间范围</legend>
        <div className="scan-options">
          <label>时间范围 <select aria-label="时间范围" value={mode} onChange={e => {
            setMode(e.target.value)
            setStart('')
            setEnd('')
          }}>
            <option value="1">最近 24 小时</option><option value="7">最近 7 天</option>
            <option value="30">最近 30 天</option><option value="dates">自定义日期</option>
            <option value="utc">精确 UTC 时刻</option>
          </select></label>
          {(mode === 'dates' || mode === 'utc') && <>
            <label>开始{mode === 'dates' ? '日期' : ' UTC'} <input required type={mode === 'dates' ? 'date' : 'text'}
              value={start} onChange={e => setStart(e.target.value)} /></label>
            <label>结束{mode === 'dates' ? '日期' : ' UTC'} <input required type={mode === 'dates' ? 'date' : 'text'}
              value={end} onChange={e => setEnd(e.target.value)} /></label>
          </>}
          {mode === 'dates' && <label>时区 <input required value={zone} onChange={e => setZone(e.target.value)} /></label>}
        </div>
        <p className="hint">单次最多 90×24 小时。{mode === 'dates' ? '日期包含首尾整天。' : mode === 'utc' ? '使用 ISO 8601 时刻，例如 2026-11-01T00:00:00.000Z。' : ''}</p>
      </fieldset>
      <div className="actions"><button disabled={!sourcesChosen.length || preview.isPending}>预览扫描策略</button></div>
      {preview.isError && <Problem error={preview.error} />}
    </form>
    {confirmed && <section className="panel" aria-label="本次预览">
      <h2>本次预览</h2>
      <Strategy plan={confirmed.plan} />
      {!confirmed.scanEnabled && <p className="notice">当前为只读模式。启动服务时启用写开关后可开始扫描。</p>}
      {!!current && <p className="notice">已有采集任务，待它完成后可开始本次预览。</p>}
      <button disabled={!confirmed.scanEnabled || !!current || launch.isPending || launch.isError}
        type="button" onClick={() => launch.mutate(confirmed.id)}>主动开始扫描</button>
      {launch.isError && <Problem error={launch.error} />}
    </section>}
    {selected && <Result query={detail}>{data => <section className="panel" aria-label="来源级进度与结果">
      <div className="section-head">
        <h2>来源级进度与结果 <Badge good={data.state === 'COMPLETE'}>{states[data.state] ?? data.state}</Badge></h2>
        {!active(data) && <button type="button" onClick={() => backfill(data.plan, data.steps.map(step => step.source))}>回填本次区间</button>}
      </div>
      <p className="mono">{data.id} · {data.triggerKind === 'WEB_MANUAL' ? '工作台手动接纳' : 'CLI 手动接纳'} {time(data.acceptedAt)}</p>
      <p>实际开始 {time(data.startedAt)} · 实际结束 {time(data.endedAt)}</p>
      <Operation action="自主扫描" stage={states[data.state]??data.state} active={active(data)}
        target={data.steps.map(step=>step.label).join('、')}
        elapsed={data.startedAt&&data.endedAt?Math.max(0,Date.parse(data.endedAt)-Date.parse(data.startedAt)):null}/>
      <div aria-live="polite">{data.steps.map(step => <SourceResult key={step.source} step={step} current={active(data)}
        backfill={() => backfill(data.plan, [step.source])} />)}</div>
      <details><summary>查看本次窗口、关键词与查询条件</summary><Strategy plan={data.plan} /></details>
    </section>}</Result>}
    <section className="panel" aria-label="扫描范围历史">
      <div className="section-head"><h2>扫描范围历史</h2>
        <button type="button" onClick={() => void history.refetch()}>刷新扫描历史</button>
      </div>
      <p className="hint">覆盖按本次平台查询和词表记录。未列出的区间没有本控制台的覆盖证据，可手动选择重叠区间补采。</p>
      <Result query={history}>{data => <>
        {!data.items.length && <p className="notice">尚未扫描。</p>}
        {data.items.map(entry => <div key={entry.id} className="list-row">
          <Link to={'?task=' + entry.id}>{time(entry.plan.window.start)} 至 {time(entry.plan.window.end)}</Link>
          <p>{entry.steps.map(step => step.label + ' ' + (states[step.state] ?? step.state)).join(' · ')}</p>
        </div>)}
        <div className="actions">
          <button type="button" disabled={historyPage === 0} onClick={() => setHistoryPage(n => n - 1)}>上一页</button>
          <button type="button" disabled={!data.hasNext} onClick={() => setHistoryPage(n => n + 1)}>下一页</button>
        </div>
      </>}</Result>
    </section>
  </>
}
