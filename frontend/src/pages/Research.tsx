// 科研机会工作台。证据选择、一次性确认、状态和历史使用同源 API，所有研究资料按文本渲染。
import { KnowledgeActions, SaveOpportunity } from '../components/KnowledgeActions'
import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ApiError, request } from '../api/client'
import { useAi, settings } from '../api/analysis'
import { bool, list, nullable, num, object, shape, str } from '../api/decode'
import { Heading, Operation, Problem, Result } from '../components/Common'

const option=shape({key:str,type:str,title:str,version:str,limit:str})
const catalog=shape({versions:list(option),options:list(option)})
const preview=shape({id:str,evidence:str,sha256:str,provider:str,recipient:str,model:str,protocol:str,template:str,instructions:str,expiresAt:str})
const task=shape({id:str,active:bool,stage:str})
const entry=shape({id:str,resource:str,version:str,provider:str,recipient:str,requestedModel:str,actualModel:nullable(str),
  template:str,startedAt:str,endedAt:nullable(str),status:str,requests:nullable(num),elapsedMillis:nullable(num),diagnostic:nullable(str)})
const refs=list(str)
const question=shape({question:str,why:str,feasibility:str,unit:str,coverage:str,risks:str,refs,
  files:list(shape({ref:str,known:list(str),missing:list(str)})),facts:list(shape({ref:str,path:str,value:v=>v}))})
const evaluation=shape({decision:str,classification:list(shape({type:str,reason:str,inferred:bool,refs})),
  dimensions:list(shape({dimension:str,level:str,reason:str,uncertainty:str,refs})),
  opportunities:list(shape({titleZh:str,titleEn:str,direction:str,feasibility:str,background:str,problem:str,
    motivation:str,contribution:str,refs,questions:list(question),constraints:str,next:str,
    design:shape({steps:str,cleaning:str,sampling:str,annotation:str,statistics:str,confounding:str,validity:str,seed:num}),
    novelty:shape({reported:str,interpretation:str,hypothesis:str,gap:str,search:list(str),refs})}))})
const report=shape({entry,evidence:str,sha256:str,terminal:nullable(str),usage:nullable(object),evaluation:nullable(evaluation)})
const history=shape({entries:list(entry),hasNext:bool})
const labels: Record<string,string>={
  original_dataset:'原创科研数据集',derived_dataset:'衍生数据集',benchmark:'Benchmark',agent_trace:'Agent 轨迹',
  experiment_result:'实验结果',replication:'论文复现材料',tool:'研究工具',infrastructure:'运行基础设施',outside_se:'非软件工程',unknown:'未知',
  empirical_se:'实证软件工程',msr:'MSR',ai4se:'AI4SE',agentic_se:'Agentic SE',testing:'软件测试',maintenance:'软件维护',
  evolution:'软件演化',review:'代码审查',requirements:'需求工程',cicd:'CI/CD',technical_debt:'技术债务',other:'其他',
  feasible:'可行',conditional:'有条件可行',unsuitable:'暂不适合',high:'高',medium:'中',low:'低',
  relevance:'研究相关性',availability:'数据可获得性',sufficiency:'数据充分性',reproducibility:'可复现性',
  opportunity:'研究机会',effort:'实施可行性',evidence:'证据充分性',
  METADATA:'资源元数据',RELATION:'关联',PAPER_ABSTRACT:'论文摘要',PAPER_ANALYSIS:'论文分析',LOCAL_EDA:'本地 EDA',
  MANIFEST:'文件清单',VIEWER:'Dataset Viewer',LITERATURE:'相关文献',
  accepted:'已接纳',pending:'结果待确认',inference:'正在推理',validation:'正在校验',validated:'结构校验通过',
  failed:'推理失败',invalid:'输出校验失败',unconfirmed:'保存结果待确认',
}
const filters=[
  ['direction','研究方向','empirical_se msr ai4se agentic_se testing maintenance evolution review requirements cicd technical_debt other'],
  ['type','资源类型','original_dataset derived_dataset benchmark agent_trace experiment_result replication tool infrastructure outside_se unknown'],
  ['feasibility','当前可行性','feasible conditional unsuitable'],
] as const
const label=(name:string)=>labels[name]??name

/** 详情页传入明确的内部身份，保留原资源和历史的返回路径。 */
export function ResearchLink({kind,id}:{kind:'candidate'|'resource',id:string}) {
  return <Link className="button" to={'/research?resource='+encodeURIComponent(kind+':'+id)}>评价科研价值</Link>
}

/** 人工收藏的跨资源书目可以选用，但只同资源的事实与分析参与默认推荐。 */
function EvidenceChoices({options, selected, busy, choose}: {
  options: ReturnType<typeof catalog>['options'], selected: string[], busy: boolean, choose: (key: string, checked: boolean) => void
}) {
  const groups = [
    ['优先核对', options.filter(o=>['PAPER_ABSTRACT','PAPER_ANALYSIS','LOCAL_EDA'].includes(o.type))],
    ['平台和关联证据', options.filter(o=>!['PAPER_ABSTRACT','PAPER_ANALYSIS','LOCAL_EDA','LITERATURE'].includes(o.type))],
    ['从相关文献历史手动添加', options.filter(o=>o.type==='LITERATURE')]
  ] as const
  function choices(rows: typeof options) {
    return <div className="research-options">{rows.map(o=><label key={o.key}>
      <input type="checkbox" checked={selected.includes(o.key)}
        disabled={busy || selected.length>=10 && !selected.includes(o.key)}
        onChange={event=>choose(o.key,event.target.checked)}/>
      <span><b>{label(o.type)} · {o.title}</b><small>{o.version}
        {['LOCAL_EDA','PAPER_ANALYSIS'].includes(o.type) && ' · 报告 ' + o.key.slice(-8)} · {o.limit}</small></span>
    </label>)}</div>
  }
  return <>{groups.filter(([,rows])=>rows.length>0).map(([title,rows])=>title.startsWith('从')
    ? <details key={title}><summary>{title}（{rows.length}）</summary>
      <p className="hint">这些是独立检索命中。请逐条核对相关性。</p>{choices(rows)}</details>
    : <section className="evidence-group" aria-label={title} key={title}><h4>{title}</h4>{choices(rows)}</section>)}</>
}

/** 确认证据生成后只能提交该预览，选择变化时清除旧预览。 */
function Prepare({owner,evidence,onHistory}:{owner:string,evidence:string,onHistory:(id:string)=>void}) {
  const path='research/sources/'+owner.replace(':','/')
  const options=useQuery({queryKey:[path],queryFn:({signal})=>request(path,catalog,{signal})})
  const ai=useAi(),client=useQueryClient()
  const [version,setVersion]=useState(''),[selected,setSelected]=useState<string[]>(evidence?[evidence]:[])
  const [current,setCurrent]=useState<ReturnType<typeof preview>|null>(null)
  const [confirmed,setConfirmed]=useState(false),[job,setJob]=useState('')
  const prepare=useMutation({retry:false,mutationFn:(params:URLSearchParams)=>request(path+'/preview?'+params,preview),
    onSuccess:data=>{setCurrent(data);setConfirmed(false)}})
  const start=useMutation({retry:false,mutationFn:(id:string)=>request('research/confirm/'+id,task,{method:'POST',status:202}),
    onSuccess:data=>{client.setQueryData(['research-job',data.id],data);setJob(data.id);setCurrent(null);onHistory(data.id)}})
  const aiAction=useMutation({retry:false,mutationFn:(path:string)=>request('ai/'+path,settings,{method:'POST'}),
    onSuccess:data=>{client.setQueryData(['ai'],data);setCurrent(null)}})
  const status=useQuery({queryKey:['research-job',job],queryFn:({signal})=>request('research/jobs/'+job,task,{signal}),
    enabled:!!job,refetchInterval:q=>q.state.data?.active===false?false:700})
  const busy=prepare.isPending || start.isPending || aiAction.isPending || !!status.data?.active
  const ready=ai.data?.enabled && ai.data.session.permitted && !!ai.data.session.selection
  const reason=!ai.data ? '正在读取模型设置。' : !ai.data.enabled ? '当前以只读方式运行。'
    : !ai.data.session.permitted ? '请先连接模型，并确认推理权限。' : !ai.data.session.selection ? '请先选择模型。' : ''
  return <section className="panel padded research-panel">
    <h2>准备科研评价</h2>
    <Result query={options}>{data=><>
      <label>资源元数据版本 <select aria-label="资源元数据版本" disabled={busy} value={version || data.versions[0]?.key}
        onChange={e=>{setVersion(e.target.value);setCurrent(null)}}>
        {data.versions.map(v=><option key={v.key} value={v.key}>{v.title} · {v.version}</option>)}
      </select></label>
      <h3>选择已有证据</h3>
      <p>已选 {data.options.filter(item=>selected.includes(item.key)).length} 项。逐项核对版本、范围和使用许可。</p>
      {evidence && !data.options.some(item=>item.key===evidence) && <p className="notice">该报告不在当前资源的可用证据目录中。</p>}
      <EvidenceChoices options={data.options} selected={selected} busy={busy}
        choose={(key,checked)=>{setSelected(checked?[...selected,key]:selected.filter(value=>value!==key));setCurrent(null)}}/>
      {ai.data && <div className="actions">
        <label>评价服务商 <select aria-label="评价服务商" disabled={busy || !ai.data.enabled} value={ai.data.service.id}
          onChange={e=>aiAction.mutate('provider/'+e.target.value)}>
          {ai.data.services.map(s=><option key={s.id} value={s.id}>{s.label}</option>)}</select></label>
        <label>评价模型 <select aria-label="评价模型" disabled={busy || !ai.data.enabled} value={ai.data.session.selection}
          onChange={e=>aiAction.mutate('select/'+ai.data.catalog+'/'+ai.data.models.findIndex(m=>m.slug===e.target.value))}><option value="" disabled>选择模型</option>
          {!ai.data.models.some(m=>m.slug===ai.data?.session.selection) && ai.data.session.selection &&
            <option value={ai.data.session.selection}>{ai.data.session.selection}</option>}
          {ai.data.models.map(m=><option key={m.slug} value={m.slug}>{m.name}</option>)}
        </select></label>
        <Link to="/ai">连接账户及加载模型目录</Link>
      </div>}
      <button disabled={!ready || busy} onClick={()=>prepare.mutate(new URLSearchParams({
        version:version || data.versions[0]?.key || '',selection:selected.filter(key=>data.options.some(option=>option.key===key)).join(','),
      }))}>预览待发送证据</button>
      {!ready && <p>{reason} <Link to="/ai">打开模型设置</Link></p>}
    </>}</Result>
    {current && <section aria-label="发送确认">
      <h3>发送确认</h3>
      <p>{current.provider} · {current.model} · {current.recipient} · {current.protocol}</p>
      <p><b>证据 SHA-256</b> <code>{current.sha256}</code></p>
      <EvidencePreview raw={current.evidence}/>
      <details><summary>查看实际输入原文与 {current.template} 指令</summary>
        <pre className="research-text">{current.evidence}</pre><pre className="research-text">{current.instructions}</pre></details>
      <p>有效期至 {new Date(current.expiresAt).toLocaleTimeString()}。须核对使用和传输许可。</p>
      <label><input type="checkbox" checked={confirmed} onChange={e=>setConfirmed(e.target.checked)}/>
        我已核对证据、接收方和使用许可，同意发起一次推理</label>{' '}
      <button disabled={!confirmed || busy || !ready} onClick={()=>start.mutate(current.id)}>确认并评价</button>
    </section>}
    {status.data && <Operation action="科研价值评价" stage={label(status.data.stage)} active={status.data.active} id={job}
      target={options.data?.versions[0]?.title}/>}
    {[ai.error,prepare.error,start.error,aiAction.error,status.error].filter((error): error is Error=>error!==null).map((error,i)=><Problem key={i} error={error}/>)}
  </section>
}

/** 本地证据以文本显示。结构损坏时仍能查看原文。 */
function formatInput(raw:string) {
  try { return JSON.stringify(JSON.parse(raw),null,2) } catch { return raw }
}

/** 显示实际预览内容的来源和范围，完整输入仍可展开。 */
function EvidencePreview({raw}:{raw:string}) {
  try {
    const entries=list(shape({id:str,type:str,version:str,scope:str,limit:str}))(object(JSON.parse(raw)).evidence)
    return <ul className="evidence-preview">{entries.map(entry=><li key={entry.id}>
      <strong>{entry.id} · {label(entry.type)}</strong><span>{entry.version} · {entry.scope}</span>
      <small>{entry.limit}</small>
    </li>)}</ul>
  } catch { return <p>展开核对原始证据。</p> }
}

function Review({id}:{id:string}) {
  const client=useQueryClient()
  const data=useQuery({queryKey:['research-report',id],queryFn:({signal})=>request('research/history/'+id,report,{signal})})
  const status=useQuery({queryKey:['research-job',id],queryFn:({signal})=>request('research/jobs/'+id,task,{signal}),retry:false,
    enabled:data.data?.entry.status==='pending',
    refetchInterval:q=>q.state.data?.active?700:false})
  const finalized=status.data?.active===false
  useEffect(()=>{
    if(!finalized) return
    void client.invalidateQueries({queryKey:['research-report',id]})
    void client.invalidateQueries({queryKey:['research-history']})
  },[client,id,finalized])
  return <Result query={data}>{r=><section className="panel padded research-panel">
    <h2>科研价值报告</h2>
    <KnowledgeActions kind="EVALUATION" identity={id} label="科研评价报告"/>
    <p>{r.entry.resource} · {r.entry.version} · {label(status.data?.active?status.data.stage:r.entry.status)}</p>
    {r.entry.status==='pending'&&status.error instanceof ApiError&&status.error.status===404 &&
      <p className="notice">当前进程没有这项任务的状态。请以持久记录为准，稍后重新读取。</p>}
    <p>{r.entry.provider} · {r.entry.requestedModel} · {r.entry.recipient}。响应模型 {r.entry.actualModel ?? '未知'}。
      推理请求 {r.entry.requests ?? '待确认'} 次，耗时 {r.entry.elapsedMillis ?? '未知'} 毫秒。</p>
    <p>Token 用量 {typeof r.usage?.total_tokens==='number'?r.usage.total_tokens.toLocaleString():'未知'} · 模板 {r.entry.template}</p>
    {r.entry.diagnostic && <div className="notice error"><p>{r.entry.status==='invalid'
      ? '模型响应没有通过证据校验。这次记录无法保存为研究机会。' : label(r.entry.status)}</p>
      <details><summary>技术诊断</summary><p>{r.entry.diagnostic}</p></details></div>}
    <div className="actions"><a download={id+'.json'} href={'/api/v1/research/history/'+id}>导出 JSON</a>
      <a download={id+'.md'} href={'/api/v1/research/history/'+id+'?format=markdown'}>导出 Markdown</a></div>
    {r.evaluation && <><p>{r.evaluation.decision}</p><h3>资源分类</h3>
      <ul>{r.evaluation.classification.map(c=><li key={c.type}><b>{label(c.type)}</b> · {c.inferred?'推断':'有资料依据'} · {c.reason} ({c.refs.join(', ')})</li>)}</ul>
      <h3>评价维度</h3><ul>{r.evaluation.dimensions.map(d=><li key={d.dimension}>
        <b>{label(d.dimension)} · {label(d.level)}</b> · {d.reason} ({d.refs.join(', ')})。{d.uncertainty}</li>)}</ul>
      <h3>研究机会</h3>{r.evaluation.opportunities.length===0 && <p>本次评价没有给出选题。</p>}
      {r.evaluation.opportunities.map((o,i)=><article key={i} className="research-opportunity">
        <h4>{o.titleZh}</h4><SaveOpportunity evaluation={id} position={i}/><p lang="en">{o.titleEn}</p><p>{label(o.direction)} · {label(o.feasibility)} · {o.refs.join(', ')}</p>
        <dl><dt>研究背景与现实问题</dt><dd>{o.background} {o.problem}</dd>
          <dt>研究动机与预期贡献</dt><dd>{o.motivation} {o.contribution}</dd>
          <dt>主要困难与投入</dt><dd>{o.constraints}</dd><dt>下一项验证</dt><dd>{o.next}</dd></dl>
        {o.questions.map((q,j)=><details key={j}><summary>RQ {j+1} · {q.question} · {label(q.feasibility)}</summary>
          <p>{q.why}</p><p>分析单位 · {q.unit}。覆盖 · {q.coverage}。风险与补充 · {q.risks}</p>
          <p>证据编号 · {q.refs.join(', ')}</p>
          <ul>{q.files.map(f=><li key={f.ref}>{f.ref} · 已有字段 {f.known.join('、') || '无'} · 待补字段 {f.missing.join('、') || '无'}</li>)}</ul>
          {!!q.facts.length && <ul>{q.facts.map((f,k)=><li key={k}>{f.ref}{f.path} = {f.value==null?'未知':String(f.value)}</li>)}</ul>}
        </details>)}
        <details><summary>实验设计与新颖性验证</summary>
          <dl><dt>步骤与比较</dt><dd>{o.design.steps}</dd><dt>清洗</dt><dd>{o.design.cleaning}</dd>
            <dt>抽样与标注</dt><dd>{o.design.sampling} {o.design.annotation}。种子 {o.design.seed}。</dd>
            <dt>统计方案</dt><dd>{o.design.statistics}</dd><dt>混杂与有效性</dt><dd>{o.design.confounding} {o.design.validity}</dd>
            <dt>已报告工作</dt><dd>{o.novelty.reported} ({o.novelty.refs.join(', ')})</dd>
            <dt>解释与区别</dt><dd>{o.novelty.interpretation}</dd><dt>待验证假设与空白</dt><dd>{o.novelty.hypothesis} {o.novelty.gap}</dd>
            <dt>检索词</dt><dd>{o.novelty.search.join('、')}</dd></dl>
        </details>
      </article>)}
    </>}
    <details><summary>核对实际发送的证据与限制</summary><p>SHA-256 · {r.sha256}</p>
      <pre className="research-text">{formatInput(r.evidence)}</pre></details>
  </section>}</Result>
}

/** 历史通过 URL 恢复筛选与报告。只轮询正在运行的报告状态。 */
export function Research() {
  const [params,setParams]=useSearchParams()
  const owner=params.get('resource')??'',id=params.get('report')??''
  const source=params.get('evidence')??''
  const evidence=/^d[0-9a-f-]{36}$/i.test(source)?source:''
  const valid=/^(candidate|resource):(0|[1-9][0-9]{0,18})$/.test(owner)
  const filter=new URLSearchParams()
  for (const [key] of filters) filter.set(key,params.get(key)??'')
  filter.set('owner',valid?owner:'')
  filter.set('page',params.get('page')??'0')
  const page=Number(filter.get('page'))
  const data=useQuery({queryKey:['research-history',filter.toString()],queryFn:({signal})=>request('research/history?'+filter,history,{signal}),
    refetchInterval:q=>q.state.data?.entries.some(row=>row.status==='pending')?1700:false})
  function change(key:string,value:string) {
    setParams(previous=>{const next=new URLSearchParams(previous);if(value) next.set(key,value);else next.delete(key)
      if (filters.some(([name])=>key===name)) next.delete('page');return next})
  }
  return <><Heading title="科研机会"/>
    {valid?<><Link to={(owner.startsWith('candidate:')?'/candidates/':'/resources/')+owner.split(':')[1]+
      (evidence?'?'+new URLSearchParams({data:'reports:'+evidence.slice(1)}):'')}>返回调查对象</Link>
      <Prepare key={owner+evidence} owner={owner} evidence={evidence} onHistory={id=>change('report',id)}/></>
      :<p>从 <Link to="/library">科研资源库</Link> 中选择资源，准备科研评价。</p>}
    {id && <Review key={id} id={id}/>}
    <section className="panel padded research-panel"><h2>科研评价历史</h2>
      {valid && <Link to="/research">浏览全部资源的评价</Link>}
      <div className="actions">{filters.map(([key,title,values])=><label key={key}>{title} <select value={params.get(key)??''}
        onChange={e=>change(key,e.target.value)}><option value="">全部</option>
        {values.split(' ').map(v=><option key={v} value={v}>{label(v)}</option>)}</select></label>)}</div>
      <Result query={data}>{list=><>{list.entries.length?<ul>{list.entries.map(row=><li key={row.id}>
        <button onClick={()=>change('report',row.id)}>{row.resource} · {new Date(row.startedAt).toLocaleString()} · {label(row.status)}</button>
        {' '}{row.version} · {row.requestedModel}</li>)}</ul>:<p>当前条件下没有评价记录。</p>}
        <div className="actions"><button disabled={page<=0} onClick={()=>change('page',String(page-1))}>上一页</button>
          <button disabled={!list.hasNext} onClick={()=>change('page',String(page+1))}>下一页</button></div></>}</Result>
    </section>
  </>
}
