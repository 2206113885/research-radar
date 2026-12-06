// 科研资源页。检索条件随 URL 保存，服务器分页，平台正文和卡片始终作为纯文本显示。
import { Investigation } from '../components/Investigation'
import { KnowledgeActions } from '../components/KnowledgeActions'
import { InvestigationEvaluation } from './Research'
import { RelationPanel } from './Relations'
import { DataAnalysisPanel } from './DataAnalysis'
import { useEffect, useState } from 'react'
import { Link, useLocation, useParams, useSearchParams } from 'react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { bool, list, nullable, num, object, shape, str } from '../api/decode'
import { request } from '../api/client'
import { useRead } from '../api/queries'
import { External, Fields, Heading, Pager, Problem, Result, time } from '../components/Common'
import { switchScope } from '../api/investigationScope'

const platforms = { GITHUB_REPOSITORY: 'GitHub 候选仓库', HF_DATASET: 'Hugging Face 数据集仓库' }
const label = (key: string) => key === 'GITHUB_REPOSITORY' ? platforms.GITHUB_REPOSITORY : platforms.HF_DATASET
const item = shape({ id:num, source:str, path:str, description:nullable(str), created:str, modified:str, firstSeen:str, lastSeen:str })
const pageData = shape({total:num, items:list(item)})
const snapshot = shape({path:str, url:str, stableId:str, created:str, modified:str, fields:object})
const detail = shape({source:str, latest:snapshot, firstSeen:str, lastSeen:str, hasNext:bool,
  history:list(shape({seq:str,runId:str,seen:str,matches:list(str),changes:list(str),snapshot}))})
const run = shape({id:str,source:str,started:str,windowStart:str,outcome:str,reason:str,fresh:num,changed:num,known:num,
  visited:num,distinctPublic:num,matched:num,distinctMatched:num,excluded:num,invalid:num,elapsedMillis:num,
  requests:list(str),statuses:list(str),limits:list(str),pages:list(shape({term:str,mode:str,page:num,total:nullable(num),received:num}))})
const status = shape({scanEnabled:bool, active:nullable(str), failure:str, runs:list(run)})
const show = (value:unknown) => value == null || value === '' ? '未知' : typeof value === 'string' ? value : JSON.stringify(value,null,2)

/** 两个固定按钮共用后台位置；任务完成后刷新资源列表和详情。 */
function ResourceScans() {
  const client = useQueryClient()
  const scans = useQuery({queryKey:['resource-scans'],queryFn:({signal}) => request('resource-scans', status, {signal}),
    refetchInterval:q => q.state.data?.active ? 1200 : 10000})
  const latest = scans.data?.runs[0]?.id
  useEffect(() => { if (latest) void client.invalidateQueries({queryKey:['resources']}) },[client,latest])
  const start = useMutation({mutationFn:(slug:string) => request('resource-scans/'+slug,shape({id:str}),{method:'POST',status:202}),
    retry:false,onSuccess:() => scans.refetch()})
  const disabled = !scans.isSuccess || !scans.data.scanEnabled || !!scans.data.active || start.isPending
  return <section className="panel"><h2>资源扫描</h2>
    <div className="actions"><button disabled={disabled} onClick={() => start.mutate('github')}>扫描 GitHub</button>
      <button disabled={disabled} onClick={() => start.mutate('huggingface')}>扫描 Hugging Face</button></div>
    {start.isError && <Problem error={start.error}/>}
    <Result query={scans}>{s => <>
      {!s.scanEnabled && <p>本机只读模式。扫描需以 --radar.web.scan-enabled=true 启动。</p>}
      {s.active && <p role="status">正在采集 · {s.active}</p>}{s.failure && <p role="alert">{s.failure}</p>}
      {!s.runs.length && <p>尚无资源扫描记录。</p>}
      {s.runs.map(r => <details key={r.id}><summary>{label(r.source)} · {r.outcome} · 新增 {r.fresh} / 变化 {r.changed} / 重复 {r.known}</summary>
        <p>{time(r.windowStart)} 至 {time(r.started)} · 用时 {(r.elapsedMillis/1000).toFixed(1)} 秒</p>
        <p>访问 {r.visited} 条 · 公开身份 {r.distinctPublic} 个 · 命中 {r.matched} 条 / {r.distinctMatched} 个身份 · 排除 {r.excluded} 条 · 无效 {r.invalid} 条</p>
        {r.reason && <p>{r.reason}</p>}{r.limits.map(reason=><p key={reason}>{reason}</p>)}
        <details><summary>请求 {r.requests.length} 次 · 已解析 {r.pages.length} 页</summary>
          {r.pages.map((p,i)=><p key={i}>{p.term} · {p.mode} · 第 {p.page} 页收到 {p.received} 条 · 平台总数 {p.total ?? '未知'}</p>)}
          {r.requests.map((q,i)=><p className="paper-summary" key={i}>{r.statuses[i] ?? '未取得响应'} · {q}</p>)}
        </details><p>运行编号 {r.id}</p></details>)}
    </>}</Result></section>
}

/** 切换检索字段回到首页；浏览器后退恢复上次查询位置。 */
export function Resources() {
  const [params,setParams] = useSearchParams()
  const q = params.get('q') ?? '', source = params.get('source') ?? '', sort = params.get('sort') ?? 'modified'
  const page = Math.max(0,Number(params.get('page')) || 0)
  const [draft,setDraft] = useState(q)
  useEffect(()=>setDraft(q),[q])
  function change(key:string,value:string) {
    const next = new URLSearchParams(params)
    next.delete('page')
    if (value) next.set(key,value)
    else next.delete(key)
    setParams(next)
  }
  const data = useRead('resources?' + new URLSearchParams({q,source,sort,page:String(page)}),pageData)
  return <><Heading title="科研资源"><Link className="button" to="/scan-console?source=GITHUB%2CHUGGINGFACE">发现仓库</Link></Heading><p className="hint">按仓库元数据发现软件工程研究线索。科研用途和数据内容变化仍需查阅原始材料。</p>
    <section className="panel"><h2>仓库检索</h2>
      <form className="paper-filters" onSubmit={e=>{e.preventDefault();change('q',draft.trim())}}>
        <label>关键词<input value={draft} maxLength={200} onChange={e=>setDraft(e.target.value)} placeholder="仓库路径、描述或标签"/></label>
        <button>检索</button><label>资源来源<select value={source} onChange={e=>change('source',e.target.value)}>
          <option value="">全部来源</option>{Object.entries(platforms).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select></label>
        <label>时间排序<select value={sort} onChange={e=>change('sort',e.target.value)}><option value="modified">最近修改</option>
          <option value="created">最近创建</option></select></label></form>
      <Result query={data}>{d=><>{d.items.map(r=><article className="paper-entry" key={r.id}><small>{label(r.source)}</small>
        <h3><Link to={'/resources/'+r.id+'?'+params}>{r.path}</Link></h3><p>{r.description}</p>
        <p>创建 {time(r.created)} · 修改 {time(r.modified)}</p><p>首次发现 {time(r.firstSeen)} · 最近发现 {time(r.lastSeen)}</p>
      </article>)}{!d.items.length && <p>当前条件下没有科研资源。</p>}
        <Pager page={page} size={10} total={d.total} onPage={n=>change('page',String(n))}/></>}</Result>
    </section><details className="legacy-tools"><summary>旧版仓库扫描与运行记录</summary><ResourceScans/></details></>
}

/** Hub 的多个配置可以声明不同的字段和拆分。保留配置名，避免将其合并成一个推断出的模式。 */
function cardValues(card:Record<string,unknown>, field:'features'|'splits'):unknown {
  const values: {config:unknown, value:unknown}[] = []
  for (const section of [card.dataset_info,card.configs]) {
    for (const entry of Array.isArray(section) ? section : [section]) {
      if (!entry || typeof entry !== 'object' || Array.isArray(entry)) continue
      const config = object(entry)
      if (config[field] != null) values.push({config:config.config_name,value:config[field]})
    }
  }
  return values.length ? values : card[field]
}

/** 从平台原始字段读取声明，缺失信息显示未知。链接由后端根据核对过的仓库路径构造。 */
export function ResourceDetail() {
  const {id} = useParams()
  const location = useLocation()
  const [params,setParams] = useSearchParams()
  const page = Math.max(0,Number(params.get('historyPage')) || 0)
  const fixed = params.get('observation') ?? ''
  const data = useRead('resources/'+id+'?'+new URLSearchParams({page:String(page),...(fixed?{observation:fixed}:{})}),detail)
  function turn(n:number) { const next = new URLSearchParams(params); next.set('historyPage',String(n)); setParams(next) }
  const back = new URLSearchParams(location.search)
  for (const field of ['historyPage','observation','step','data','dataJob','report','evidence','evidenceKeys',
    'evidenceVersion','evaluationPage','relationJob']) back.delete(field)
  return <>
    <Result query={data}>{d=>{
      const selected=fixed?d.history.find(history=>history.seq===fixed):undefined
      if(fixed&&!selected) return <p className="notice error" role="alert">固定观察不属于当前资源或已不可读。{' '}
        <Link to={switchScope(params,'observation','')}>返回最新观察</Link></p>
      const r=selected?.snapshot??d.latest, f=r.fields, hf=d.source==='HF_DATASET'
      const card = f.cardData && typeof f.cardData === 'object' && !Array.isArray(f.cardData) ? object(f.cardData) : {}
      const tags=Array.isArray(f.tags) ? f.tags.filter((v):v is string=>typeof v==='string') : []
      const references = tags.filter(t=>/^(arxiv|doi):/i.test(t))
      for (const key of ['arxiv','doi']) if (card[key]) references.push(key + ' · ' + show(card[key]))
      const official = (hf ? 'https://huggingface.co/datasets/' : 'https://github.com/') + r.path
      const safeUrl = /^[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)?$/.test(r.path)
        && r.path.split('/').every(part=>part!=='.' && part!=='..') && official===r.url
      const license = card.license ?? f.license ?? tags.find(t=>t.startsWith('license:'))
      return <><Heading title={r.path}><Link to={'/resources?'+back}>返回仓库检索</Link></Heading>
      <p className="investigation-identity">{label(d.source)}{selected&&' · 固定观察 '+selected.seq}
        {selected&&<> · <Link to={switchScope(params,'observation','')}>返回最新观察</Link></>}</p>
      <Investigation kind="resource" id={id ?? ''}>{{
        overview:<><section className="panel resource-intro"><h2>资源概览</h2><p>{show(f.description)}</p>
        <External url={safeUrl ? official : null} label="查看原始仓库"/><Fields rows={[[ '身份依据',r.stableId],['创建时间',time(r.created)],
          ['平台修改时间',time(r.modified)],['首次发现',time(d.firstSeen)],['最近发现',time(d.lastSeen)],
          ['许可证声明',show(license)],['访问状态',hf ? '公开 · 无 gated 限制' : '公开 · 非 Fork'],
          ...(hf ? [['任务类型',show(card.task_categories ?? (tags.some(t=>t.startsWith('task_categories:')) ? tags.filter(t=>t.startsWith('task_categories:')) : null))],
            ['样本规模',show(cardValues(card,'splits') ?? card.size_categories ?? tags.find(t=>t.startsWith('size_categories:')))],['数据字段',show(cardValues(card,'features'))],['论文及 DOI 线索',references.join('、') || '未知']] as [string,string][] : [])]}/>
        {hf && <details><summary>数据集卡片元数据</summary><pre className="paper-summary">{show(f.cardData)}</pre></details>}
        <details><summary>平台元数据原文</summary><pre className="paper-summary">{show(f)}</pre></details></section>
        <section className="panel"><h2>{fixed?'固定仓库观察 ' + fixed:'观察与变化历史'}</h2>{d.history.map(h=><details key={h.runId} open={fixed?true:undefined}><summary>{time(h.seen)} · {h.changes.join('、')}</summary>
          {id&&<KnowledgeActions kind="OBSERVATION" identity={id+':'+h.seq} label="仓库观察"/>}
          {!fixed&&<Link to={switchScope(params,'observation',h.seq)}>固定此观察</Link>}
          <p>{h.matches.join('；')}</p><p>运行编号 {h.runId}</p><pre className="paper-summary">{show(h.snapshot.fields)}</pre></details>)}
          <div className="pager"><button disabled={!page} onClick={()=>turn(page-1)}>上一页观察</button>
            <button disabled={!d.hasNext} onClick={()=>turn(page+1)}>下一页观察</button></div></section></>,
        studies:<RelationPanel key={id} kind="resource" id={id ?? ''} title={r.path}/>,
        data:<DataAnalysisPanel key={'data-' + id} kind="resource" id={id ?? ''}/>,
        value:<InvestigationEvaluation key={id} kind="resource" id={id ?? ''}/>,
        plan:<section className="panel step-card"><h2>研究计划</h2>
          {id&&<KnowledgeActions kind="RESOURCE" identity={id} label="科研资源"/>}
          <Link to="/my-research?tab=projects">打开研究项目</Link>
        </section>
      }}</Investigation></>
    }}</Result></>
}
