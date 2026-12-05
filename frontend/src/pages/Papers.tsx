// 论文页只读取同源 API。URL 保留查询条件，扫描按钮提交一次，结果由运行端点轮询。
import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { bool, list, nullable, num, shape, str } from '../api/decode'
import { request } from '../api/client'
import { useRead } from '../api/queries'
import { External, Fields, Heading, Pager, Problem, Result, time, value } from '../components/Common'

/** 校验网络字段后再显示。每一行代表一个基础编号，版本数组来自库中实际观测。 */
const paper = shape({baseId:str, version:num, title:str, summary:str, authors:list(str), primaryCategory:str,
  categories:list(str), published:str, updated:str, doi:nullable(str), journal:nullable(str), abstractUrl:str, pdfUrl:nullable(str)})
const paperPage = shape({total:num, items:list(shape({paper, verifiedPdfUrl:nullable(str), versions:list(num), firstSeen:str, lastSeen:str}))})
const run = shape({id:str, startedAt:str, windowStart:str, outcome:str, reason:str, fresh:num, changed:num, known:num,
  discoveries:list(shape({baseId:str,kind:str,versions:list(num)})), retryLog:str,
  // V0.4.2 的存量事件只提供 pages、valid、matched。缺少的不同身份数应显示未知。
  visitedPositions:nullable(num), distinctVersions:nullable(num), selectedVersions:nullable(num),
  remainingPositions:nullable(num), coverageComplete:nullable(bool), paginationDrift:nullable(bool),
  versionObservations:nullable(list(shape({baseId:str,version:num,kind:str}))),
  valid:num, matched:num, requests:list(str), pages:list(shape({start:num,total:num,received:num}))})
const status = shape({scanEnabled:bool,active:nullable(str), failure:str, runs:list(run)})

/** 本页的读取与变更缓存独立于数据集；后台扫描结束后重新查询论文。 */
export function Papers() {
  const [params, setParams] = useSearchParams()
  const q = params.get('q') ?? '', category = params.get('category') ?? '', sort = params.get('sort') ?? 'published'
  const page = Math.max(0, Number(params.get('page')) || 0)
  const [draft,setDraft] = useState(q)
  useEffect(() => setDraft(q), [q])
  function change(name:string, val:string) {
    const next = new URLSearchParams(params)
    next.delete('page')
    if (name === 'q') next.delete('base')
    if (val) next.set(name,val)
    else next.delete(name)
    setParams(next)
  }
  const client = useQueryClient()
  const papers = useRead('papers?' + new URLSearchParams({q, category, sort, page:String(page), ...(params.has('base') ? {base:params.get('base') ?? ''} : {})}), paperPage)
  const scans = useQuery({queryKey:['paper-scans'], queryFn:({signal}) => request('paper-scans', status, {signal}),
    refetchInterval:query => query.state.data?.active ? 1500 : 10000})
  const latest = scans.data?.runs[0]?.id
  useEffect(() => { if (latest) void client.invalidateQueries({queryKey:['papers']}) }, [client,latest])
  const start = useMutation({mutationFn:() => request('paper-scans', shape({id:str}), {method:'POST', status:202}),
    retry:false, onSuccess:() => scans.refetch()})
  return <>
    <Heading title="论文雷达"><Link className="button" to="/scan-console?source=ARXIV">发现论文</Link></Heading>
    <p className="hint">论文列表按已收录版本展示，首次提交和修订日期分别记录。</p>
    <details className="legacy-tools"><summary>旧版 arXiv 扫描与运行记录</summary>
    <p className="hint">旧入口按过去七天首次提交采集。更精确的时间窗可在自主扫描预览。</p>
    <button disabled={!scans.data?.scanEnabled || !scans.isSuccess || !!scans.data.active || start.isPending}
      onClick={() => start.mutate()}>扫描 arXiv</button>
    {scans.data && !scans.data.scanEnabled && <p>本机只读模式。扫描需以 --radar.web.scan-enabled=true 启动。</p>}
    {start.isError && <Problem error={start.error}/>}
    <Result query={scans}>{s => <section className="panel">
      <h2>扫描记录</h2>{s.active && <p role="status">正在采集 arXiv…</p>}{s.failure && <p role="alert">{s.failure}</p>}
      {!s.runs.length && <p>尚无论文扫描记录。</p>}
      {s.runs.map(r => <details key={r.id}><summary>{time(r.startedAt)} · {r.outcome} · 新发现 {r.fresh} / 已知 {r.known} / 既有论文出现未见版本 {r.changed}</summary>
        <p>{r.reason}</p><p>{time(r.windowStart)} 至 {time(r.startedAt)} · 有效 {r.valid} 条 · 入选 {r.matched} 条 · 请求 {r.requests.length} 次</p>
        {r.coverageComplete !== null && <p>覆盖{r.coverageComplete ? '完成' : '未完成'} · 已核对位置 {r.visitedPositions}
          {' · 不同版本 '}{r.distinctVersions} · 入选不同版本 {r.selectedVersions}
          {' · 剩余位置 '}{r.remainingPositions ?? '未知'}{r.paginationDrift && ' · 分页证据不一致'}</p>}
        {r.pages.map((p,i) => <p key={i}>偏移 {p.start} · 收到 {p.received} 条 · 平台总数 {p.total}</p>)}
        {r.retryLog && <p>{r.retryLog}</p>}
        {r.discoveries.length > 0 && <ul>{r.discoveries.map(d => <li key={d.baseId}>
          {d.kind} · <Link to={'/papers?' + new URLSearchParams({q:d.baseId})}>{d.baseId}</Link> · {d.versions.map(v=>'v'+v).join('、')}
        </li>)}</ul>}
        {r.versionObservations && r.versionObservations.length > 0 && <details><summary>逐版本比较</summary>
          <ul>{r.versionObservations.map(v => <li key={v.baseId + 'v' + v.version}>{v.baseId}v{v.version} · {v.kind}</li>)}</ul>
        </details>}
        <p>运行编号 {r.id}</p>
      </details>)}</section>}</Result></details>
    <section className="panel"><h2>论文检索</h2>
      <form className="paper-filters" onSubmit={event => {event.preventDefault(); change('q',draft.trim())}}>
        <label>检索词<input value={draft} maxLength={200} onChange={e=>setDraft(e.target.value)} placeholder="题名、摘要或 arXiv 编号"/></label>
        <button>检索</button>
        <label>学科类别<select value={category} onChange={e=>change('category',e.target.value)}>
          <option value="">全部类别</option>{['cs.SE','cs.AI','cs.CL','cs.LG','cs.HC'].map(c=><option key={c}>{c}</option>)}</select></label>
        <label>时间排序<select value={sort} onChange={e=>change('sort',e.target.value)}>
          <option value="published">首次提交最近</option><option value="updated">修订时间最近</option></select></label>
      </form>
      <Result query={papers}>{data => <>
        {data.items.map(({paper:p, versions,firstSeen,lastSeen,verifiedPdfUrl}) => <article className="paper-entry" key={p.baseId}>
          <small>arXiv:{p.baseId}v{p.version} · {p.primaryCategory} · 预印本</small><h3>{p.title}</h3>
          <p>{p.authors.join('、')}</p><details><summary>摘要与版本</summary><p className="paper-summary">{p.summary}</p>
          <Fields rows={[[ '已观察版本',versions.map(v=>'v'+v).join('、')],['收录类别',p.categories.join('、')],
            ['首次提交',time(p.published)],['最近修订',time(p.updated)],['首次发现',time(firstSeen)],['最近发现',time(lastSeen)],
            ['DOI',value(p.doi)],['出版信息',value(p.journal)],['平台 PDF 地址原文',value(p.pdfUrl)]]}/></details>
          <p>版本详情与全文 {versions.map(v => <Link key={v} className="version-link"
            to={'/papers/' + p.baseId.replace('/','~') + '/' + v}>查看 v{v}</Link>)}</p>
          <External url={p.abstractUrl} label="arXiv 摘要页"/> {verifiedPdfUrl ? <External url={verifiedPdfUrl} label="已核验版本 PDF"/> : <span>无已核验的版本 PDF 地址</span>}
        </article>)}
        {!data.items.length && <p>当前条件下没有论文。</p>}
        <Pager page={page} size={10} total={data.total} onPage={n=>change('page',String(n))}/>
      </>}</Result>
    </section>
  </>
}
