// 详情页共用关联区域。提交时才发起本机任务，远端目标由服务根据标识构造。
import { useEffect, useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ApiError, request } from '../api/client'
import { bool, list, nullable, num, shape, str, type Reader } from '../api/decode'
import { External, Heading, Operation, Problem, Result, time } from '../components/Common'
import { relationEvent as event, relationJob as job, relationOutcome } from '../api/relationJobs'
import { trackTask } from '../components/WorkTasks'
import { uuid } from '../api/knowledge'

/** 明确检查从本机服务取得的结构，保留未找到目标时的可空字段。 */
const origin = shape({ field: str, snapshot: str, pdfSha256: nullable(str), page: nullable(num) })
const evidence = shape({ type: str, statement: str, raw: str, excerpt: str,
  target: nullable(shape({ kind: str, value: str, version: nullable(num) })), origin })
const row = shape({ edge: shape({ id: num, source: str, extractedAt: str, evidence }),
  incoming: bool, sourceHref: str, target: nullable(shape({ href: str, benchmark: bool })),
  state: str, verification: nullable(event), official: nullable(str) })
const view = shape({ rows: list(row), hasNext: bool, benchmark: bool, official: nullable(str), active: bool, enabled: bool })
const literature = shape({ events: list(event), active: bool, enabled: bool })

const types: Record<string,string> = {
  DATASET: '数据集关联声明', REPRODUCTION: '复现材料声明', HUB_DATASET: 'Hub 数据集关联声明',
  SUPPLEMENT: '补充资源声明', CITATION: '引用声明', VERSION: '版本关系', MENTION: '资源提及', SAME_DOI: '自身 DOI 身份',
  CLUE: '关联线索'
}
const states: Record<string,string> = {
  EXTRACTED: '已提取的声明', UNVERIFIED: '尚未核实', TARGET_FOUND: '已找到对应目标',
  RELATION_VERIFIED: '明确声明已核实', CONFLICT: '身份或证据冲突', UNAVAILABLE: '目标不可用',
  INVALID: '标识无效或未支持', FAILED: '查询失败'
}
const works: Record<string,string> = {
  DOI_EXACT: 'DOI 精确匹配', TOPIC_CANDIDATE: '主题相关候选', CITATION: 'Crossref 引用声明',
  ARXIV_BASE: 'arXiv 基础身份', ARXIV_VERSION: 'arXiv 具体版本', REPOSITORY: '仓库身份',
  DATASET_REPOSITORY: '数据集仓库身份', LOCAL_TARGET: '库内身份'
}
const modes: Record<string,string> = { title: '题名', keywords: '关键词', doi: 'DOI' }

/** 自其他页面发起的任务完成后，当前区域也能恢复操作。 */
function useRelationView<T extends {active: boolean}>(path: string, read: Reader<T>) {
  return useQuery({
    queryKey: ['relations',path],
    queryFn: ({signal}) => request(path,read,{signal}),
    refetchInterval: query => query.state.data?.active ? 1200 : false
  })
}

/** 轮询只读取已有任务。终态刷新关系列表和查询历史，POST 本身不自动重试。 */
function useRelationJob(target:string) {
  const [params,setParams]=useSearchParams()
  const location=useLocation()
  const linked=params.get('relationJob')??''
  const id=uuid(linked)?linked:''
  const cache = useQueryClient()
  const status = useQuery({
    queryKey: ['relation-job', id], enabled: !!id,
    queryFn: ({signal}) => request('relations/jobs/' + id, job, {signal}),
    refetchInterval: query => query.state.data?.active ? 800 : false, retry:false
  })
  const start = useMutation({
    mutationFn: (path: string) => request(path, shape({id: str}), {method: 'POST', status: 202}),
    retry:false, onSuccess:(task,path)=>{
      const next=new URLSearchParams(location.search);next.set('relationJob',task.id)
      if(location.pathname!=='/literature') next.set('step','studies')
      trackTask({kind:'relation',id:task.id,action:actionTitle(path),target,
        href:location.pathname+'?'+next,record:'relations/jobs/'+task.id})
      setParams(next,{replace:true,preventScrollReset:true})
    }
  })
  const done = status.data && !status.data.active
  useEffect(() => { if (done) void cache.invalidateQueries({queryKey: ['relations']}) }, [cache, done, id])
  const title=actionTitle(start.variables??status.data?.event?.action??'')
  const uncertain=status.error instanceof ApiError&&status.error.status===404
  return {start,status,title,id,uncertain,busy:start.isPending||!!id&&!status.data&&!status.isError||!!status.data?.active}
}

/** 由操作路径或登记事件决定动作名称，查询文字和平台参数无需保存进任务中心。 */
function actionTitle(path:string) {
  const action=path.split('/').at(-1)
  return action==='extract'?'提取关联':action==='enrich'?'查询官方元数据':
    action==='verify'?'核验关联':action==='literature'||path.startsWith('relations/literature/')?'查询相关文献':'关联与文献任务'
}

/** 证据中保存的 URL 由 External 按 HTTP(S) 规则展示，错误诊断只作为普通文本。 */
function Outcome({entry}: {entry: ReturnType<typeof event>}) {
  const {result: r} = entry
  return <div>
    <p>{states[r.state] ?? r.state} · {r.message} · {time(entry.finishedAt)}{r.added ? ' · 新增证据 ' + r.added : ''}</p>
    {r.attempts.length > 0 && <details><summary>平台请求诊断（{r.attempts.length}）</summary>
      <ul>{r.attempts.map((a,i) => <li key={i}>{a.status} · {a.url}</li>)}</ul></details>}
    {r.works.length > 0 && <ul>{r.works.map((item,i) => <li key={item.identifier + i}>
      {works[item.kind] ?? item.kind} · {item.kind === 'LOCAL_TARGET' ?
        <Link to={item.url}>{item.identifier}</Link> : <External url={item.url} label={item.title || item.identifier}/>}
      {item.stableId && ' · 平台身份 ' + item.stableId}</li>)}</ul>}
  </div>
}

function JobStatus({job}: {job: ReturnType<typeof useRelationJob>}) {
  return <>
    {job.start.isError && <Problem error={job.start.error}/>}
    {job.status.isError&&!job.uncertain && <Problem error={job.status.error}/>}
    {job.uncertain&&<p role="status">结果待确认。暂未查到已登记结果，可以重新读取此任务。</p>}
    {job.uncertain&&<button onClick={()=>void job.status.refetch()}>重新读取任务</button>}
    {job.busy && <Operation action={job.title} stage="正在执行" active id={job.id}/>}
    {job.status.data?.failure && <p role="alert">结果待确认 · {job.status.data.failure}</p>}
    {job.status.data?.event && <div role="status"><strong>{relationOutcome(job.status.data)} · 持久记录已登记</strong>
      <Outcome entry={job.status.data.event}/></div>}
  </>
}

/** 联网前显示真实官方收件平台，完成后展示记录的完整请求。 */
function endpointLabel(url: string) {
  const host = new URL(url).hostname
  if (host === 'doi.org') return 'api.datacite.org（核验时可查询 api.crossref.org）'
  if (host === 'arxiv.org') return 'export.arxiv.org'
  if (host === 'github.com') return 'api.github.com'
  return 'huggingface.co'
}

/** 双向浏览留在关联阶段。论文基础身份仍打开版本列表。 */
function relatedLocation(href:string) {
  return /^\/(?:candidates\/\d+|resources\/\d+|papers\/[a-zA-Z0-9.~_-]+\/\d+)$/.test(href)
    ? href+'?step=studies':href
}

/** 逆向视图显示声明的原始方向。基础 arXiv 入口进入版本列表，具体版本才有直达页。 */
export function RelationPanel({kind, id, version = 0, title}: {
  kind: 'paper' | 'candidate' | 'resource', id: string, version?: number, title?: string
}) {
  const [page, setPage] = useState(0)
  const path = 'relations/nodes/' + kind + '/' + encodeURIComponent(id) + '/' + version
  const data = useRelationView(path + '?page=' + page, view)
  const job = useRelationJob(title??kind+':'+id)
  return <section className="panel" id="investigation-studies">
    <h2>关联科研资源</h2>
    <Link to={'/literature' + (title ? '?' + new URLSearchParams({title}) : '')}>查询相关文献</Link>
    <Result query={data}>{d => <>
      {d.benchmark && <p>仓库带有基准相关标签。</p>}
      {!d.enabled && <p>本机只读模式。启用写入后可以提取和核验关联。</p>}
      <div className="pager">
        <button disabled={!d.enabled || d.active || job.busy} onClick={()=>job.start.mutate(path + '/extract')}>查找关联</button>
        {d.official && <button disabled={!d.enabled || d.active || job.busy} onClick={()=>job.start.mutate(path + '/enrich')}>查询官方补充元数据</button>}
      </div>
      {d.official && <p className="hint">补充查询目标 {endpointLabel(d.official)} · {d.official}</p>}
      {!d.rows.length && <p>当前没有已保存的关联证据。</p>}
      {d.rows.map(r => {
        const e = r.edge.evidence
        return <article className="paper-entry" key={r.edge.id}>
          <h3>{types[e.type] ?? e.type}{r.target?.benchmark && ' · Benchmark'}</h3>
          <p>{r.incoming ? '入向' : '出向'} · {r.edge.source} → {e.target ?
            e.target.value + (e.target.version ? 'v' + e.target.version : '') : e.raw} · {states[r.state] ?? r.state}</p>
          {r.incoming ? <Link to={relatedLocation(r.sourceHref)}>查看声明来源</Link>
            : r.target && <Link to={relatedLocation(r.target.href)}>查看库内目标</Link>}
          {kind==='paper'&&r.target&&r.state!=='CONFLICT'&&/^\/(resources|candidates)\/[0-9]+$/.test(r.target.href)
            && <Link to={r.target.href+'?'+new URLSearchParams({step:'value',evidenceKeys:'p'+id+'v'+version})}>以当前论文准备资源评价</Link>}
          {' '}<External url={r.official} label="原始平台入口"/>
          <details><summary>查看原始证据</summary>
            <p>{e.statement} · {e.origin.field} · 快照 {e.origin.snapshot}</p>
            {e.origin.page != null && <p>物理第 {e.origin.page} 页 · PDF SHA-256 {e.origin.pdfSha256}</p>}
            <p>原始标识 {e.raw}</p><pre className="paper-summary">{e.excerpt}</pre>
            <p>提取时间 {time(r.edge.extractedAt)}</p>
            {r.verification && <Outcome entry={r.verification}/>}
          </details>
          {r.official && !r.target && <small>库内尚无对应记录。核验使用 {endpointLabel(r.official)}。</small>}
          {!e.target && <p className="hint">原文未提供可核验的标识。可阅读出处后手动查询。</p>}
          <button disabled={!d.enabled || d.active || job.busy || !e.target}
            onClick={()=>job.start.mutate('relations/edges/' + r.edge.id + '/verify')}>核验关联</button>
        </article>
      })}
      {(page > 0 || d.hasNext) && <div className="pager">
        <button disabled={page === 0} onClick={()=>setPage(page-1)}>上一页关联</button>
        <button disabled={!d.hasNext} onClick={()=>setPage(page+1)}>下一页关联</button>
      </div>}
    </>}</Result>
    <JobStatus job={job}/>
  </section>
}

/** 题名可从论文详情带入。用户提交时才把 UTF-8 参数送给固定的 Crossref 查询。 */
export function Literature() {
  const [params] = useSearchParams()
  const [mode, setMode] = useState(params.has('title') ? 'title' : 'keywords')
  const [term, setTerm] = useState(params.get('title') ?? '')
  const history = useRelationView('relations/literature', literature)
  const task = useRelationJob('Crossref')
  return <>
    <Heading title="相关文献查询"/>
    <section className="panel">
      <p className="hint">查询发送到 api.crossref.org。搜索候选按平台相关度排序。期刊引文关系请查阅明确的引用声明。</p>
      <form onSubmit={evt => {
        evt.preventDefault()
        const encoded = Array.from(new TextEncoder().encode(term.trim()), b => b.toString(16).padStart(2,'0')).join('')
        task.start.mutate('relations/literature/' + mode + '/' + encoded)
      }}>
        <label>查询方式 <select value={mode} onChange={evt=>setMode(evt.target.value)}>
          {Object.entries(modes).map(([key,label])=><option key={key} value={key}>{label}</option>)}
        </select></label>{' '}
        <label>查询文本 <input value={term} maxLength={200} onChange={evt=>setTerm(evt.target.value)}/></label>{' '}
        <button type="submit" disabled={task.busy || !history.data?.enabled || history.data.active || !term.trim()}>查询 Crossref</button>
      </form>
      <JobStatus job={task}/>
    </section>
    <section className="panel">
      <h2>查询历史</h2>
      <Result query={history}>{d => d.events.length === 0 ? <p>尚无查询记录。</p> : d.events.map(entry =>
        <details key={entry.id}><summary>{modes[entry.source]} · {entry.result.query} · {time(entry.finishedAt)}</summary>
          <Outcome entry={entry}/></details>)}</Result>
    </section>
  </>
}
