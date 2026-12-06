// 科研机会工作台。证据选择、一次性确认、状态和历史使用同源 API，所有研究资料按文本渲染。
import { KnowledgeActions, SaveOpportunity } from '../components/KnowledgeActions'
import { useEffect, useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router'
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ApiError, request } from '../api/client'
import { useAi, settings } from '../api/analysis'
import { bool, list, nullable, num, object, shape, str } from '../api/decode'
import { Heading, Operation, Problem, Result, shortFingerprint } from '../components/Common'
import { trackTask } from '../components/WorkTasks'
import { versionScope } from '../api/investigationScope'

const option=shape({key:str,type:str,title:str,version:str,limit:str})
const catalog=shape({versions:list(option),options:list(option),recommendedVersion:nullable(str),recommended:list(str),
  incompatible:list(str),notice:str})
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
const recordKeys: Record<string,string>={data_profile:'d',data_inspection:'i',paper_analysis:'a',relation_edge:'r',relation_event:'l',paper_version:'p'}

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
      <span><b>{label(o.type)} · {o.title}</b><small>{shortFingerprint(o.version)}
        {['LOCAL_EDA','PAPER_ANALYSIS'].includes(o.type) && ' · 报告 ' + o.key.slice(-8)} · {o.limit}</small></span>
    </label>)}</div>
  }
  return <>{groups.filter(([,rows])=>rows.length>0).map(([title,rows])=>title.startsWith('从')
    ? <details key={title}><summary>{title}（{rows.length}）</summary>
      <p className="hint">这些是独立检索命中。请逐条核对相关性。</p>{choices(rows)}</details>
    : <section className="evidence-group" aria-label={title} key={title}><h4>{title}</h4>{choices(rows)}</section>)}</>
}

/** 确认证据生成后只能提交该预览，选择变化时清除旧预览。 */
function Prepare({owner,evidence,fixed='',onHistory}:{owner:string,evidence:string,fixed?:string,onHistory:(id:string)=>void}) {
  const path='research/sources/'+owner.replace(':','/')
  const ai=useAi(),client=useQueryClient()
  const location=useLocation()
  const [params,setParams]=useSearchParams()
  const initial=params.get('evidenceVersion')??''
  // 作用域显式固定时，先让报告证据接受其中的版本校验，无作用域时沿用 EDA 锚点推荐。
  const draft=params.get('evidenceKeys')
  const [chosenVersion,updateVersion]=useState(/^m[0-9]+(?:-[0-9]+)?$/.test(initial)?initial:'')
  const version=fixed||chosenVersion
  const [selected,updateSelected]=useState(draft===null?(evidence?[evidence]:[]):draft===''?[]:draft.split(','))
  function setDraft(key:string,value:string) {
    setParams(previous=>{const next=new URLSearchParams(previous);next.set(key,value);return next},
      {replace:true,preventScrollReset:true})
    setCurrent(null)
  }
  // 选择立即反馈，URL 的 replace 只负责跨阶段和刷新恢复，避免路由过渡时回弹。
  const setVersion=(value:string)=>{updateVersion(value);setDraft('evidenceVersion',value)}
  const setSelected=(value:string[])=>{updateSelected(value);setDraft('evidenceKeys',value.join(','))}
  const [lookup,setLookup]=useState(''),[search,setSearch]=useState('')
  const keys=[...new Set([...selected,...(search?[search]:[])])]
  const catalogParams=new URLSearchParams({anchor:evidence,version,selection:keys.join(',')}).toString()
  const options=useQuery({queryKey:[path,catalogParams],placeholderData:keepPreviousData,
    queryFn:({signal})=>request(path+'?'+catalogParams,catalog,{signal})})
  const [current,setCurrent]=useState<ReturnType<typeof preview>|null>(null)
  const [confirmed,setConfirmed]=useState(false),[job,setJob]=useState('')
  const prepare=useMutation({retry:false,mutationFn:(params:URLSearchParams)=>request(path+'/preview?'+params,preview),
    onSuccess:data=>{setCurrent(data);setConfirmed(false)}})
  const start=useMutation({retry:false,mutationFn:(id:string)=>request('research/confirm/'+id,task,{method:'POST',status:202}),
    onSuccess:data=>{
      const back=new URLSearchParams(location.search);back.set('report',data.id)
      trackTask({id:data.id,kind:'research',action:'科研价值评价',target:owner,href:location.pathname+'?'+back,
        record:'research/history/'+data.id})
      client.setQueryData(['research-job',data.id],data);setJob(data.id);setCurrent(null);onHistory(data.id)
    }})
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
    <Result query={options}>{data=>{
      const effective=version || data.recommendedVersion || (evidence?'':data.versions[0]?.key) || ''
      const unresolved=selected.filter(key=>!data.options.some(item=>item.key===key))
      const incompatible=selected.filter(key=>data.incompatible.includes(key))
      const recommended=data.recommended.filter(key=>!selected.includes(key))
      return <>
      {data.notice && <p className="notice">{data.notice}</p>}
      {!!version&&!data.versions.some(item=>item.key===version)&&<p className="notice error" role="alert">指定的元数据历史不存在，请选择当前对象的有效快照。</p>}
      <label>资源元数据版本 <select aria-label="资源元数据版本" disabled={busy||!!fixed} value={effective}
        onChange={e=>{setVersion(e.target.value);setCurrent(null)}}>
        <option value="" disabled>请选择对应的元数据版本</option>
        {data.versions.map(v=><option key={v.key} value={v.key}>{v.title} · {shortFingerprint(v.version)}</option>)}
      </select></label>
      {fixed&&<p className="hint">当前调查固定了元数据版本。可以回到资源标题切换版本。</p>}
      <h3>选择已有证据</h3>
      <p>已选 {selected.length} 项。逐项核对版本、范围和使用许可。</p>
      {unresolved.map(key=><div className="notice error" key={key} role="alert">
        无法在当前资源中核实证据 <code>{key}</code>。请核对历史来源，或明确移除后再预览。{' '}
        <button disabled={busy} onClick={()=>{setSelected(selected.filter(value=>value!==key));setCurrent(null)}}>移除此选择</button>
      </div>)}
      {incompatible.map(key=><div className="notice error" key={key} role="alert">
        {data.options.find(item=>item.key===key)?.title} 的文件修订与当前元数据不符。可查阅原报告，或在预览前移除。{' '}
        <button disabled={busy} onClick={()=>setSelected(selected.filter(value=>value!==key))}>移除不匹配证据</button>
      </div>)}
      {recommended.length>0 && <div className="evidence-recommendations"><h4>与当前版本相关的已登记证据</h4>
        {data.options.filter(option=>recommended.includes(option.key)).map(o=><div key={o.key}>
          <span>{label(o.type)} · {o.title}</span>
          <button disabled={busy||selected.length>=10} onClick={()=>{setSelected([...selected,o.key]);setSearch('');setCurrent(null)}}>选用此证据</button>
        </div>)}</div>}
      <EvidenceChoices options={data.options} selected={selected} busy={busy}
        choose={(key,checked)=>{setSelected(checked?[...selected,key]:selected.filter(value=>value!==key));setSearch('');setCurrent(null)}}/>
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
      <button className="primary-action" disabled={!ready||busy||options.isPlaceholderData||!data.versions.some(item=>item.key===effective)||unresolved.length>0||incompatible.length>0} onClick={()=>prepare.mutate(new URLSearchParams({
        version:effective,selection:selected.join(','),
      }))}>预览待发送证据</button>
      {!ready && <p>{reason} <Link to="/ai">打开模型设置</Link></p>}
      </>}}</Result>
    <details><summary>按记录标识查找更早的证据</summary>
      <form className="actions" onSubmit={event=>{
        event.preventDefault()
        const value=lookup.trim().replace(/^(data_profile|data_inspection|paper_analysis|relation_edge|relation_event|paper_version):/,
          (match,kind:string)=>recordKeys[kind]??match)
          .replace('/','~')
        setSearch(value);setCurrent(null)
      }}>
        <label>历史证据标识 <input value={lookup} onChange={e=>setLookup(e.target.value)} maxLength={96}/></label>
        <button disabled={busy||!lookup.trim()||selected.length>=10}>查找证据</button>
        {search && <button type="button" onClick={()=>setSearch('')}>清除查找</button>}
      </form>
      {options.isSuccess && search && (options.data.options.some(item=>item.key===search)
        ? <p role="status">已找到记录，可以在证据列表选择。</p>
        : <p role="status">当前资源未找到此记录，或该记录不可用于评价。</p>)}
    </details>
    {current && <section aria-label="发送确认">
      <h3>发送确认</h3>
      <p>{current.provider} · {current.model} · {current.recipient} · {current.protocol}</p>
      <EvidencePreview raw={current.evidence}/>
      <details><summary>查看实际输入原文与 {current.template} 指令</summary>
        <p><b>证据 SHA-256</b> <code>{current.sha256}</code></p>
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
      <strong>{entry.id} · {label(entry.type)}</strong><span>{shortFingerprint(entry.version)} · {entry.scope}</span>
      <small>{entry.limit}</small>
    </li>)}</ul>
  } catch { return <p>展开核对原始证据。</p> }
}

/** 只把存档中的稳定内部身份转换为详情链接。其余证据可查原来的摘录和使用范围。 */
const evidenceRow=shape({id:str,type:str,version:str,scope:str,limit:str,record:str,owner:str,value:object})
function evidenceLink(row:ReturnType<typeof evidenceRow>) {
  const dataset=/^(candidate|resource):([0-9]+)$/.exec(row.owner)
  const paper=/^paper:([a-z0-9./-]+):([1-9][0-9]*)$/i.exec(row.owner)
  const [kind,id='']=row.record.split(':')
  if(dataset) {
    const path='/'+(dataset[1]==='candidate'?'candidates':'resources')+'/'+dataset[2]
    if(kind==='metadata_snapshot') return path+'?snapshot='+id.split('/')[1]?.replace('-',':')
    if(kind==='resource_observation') return path+'?observation='+id.split('/')[1]
    if((kind==='data_profile'||kind==='data_inspection')&&/^[a-f0-9-]{36}$/.test(id))
      return path+'?'+new URLSearchParams({step:'data',data:(kind==='data_profile'?'reports:':'inspections:')+id})
  }
  if(paper) {
    const path='/papers/'+String(paper[1]).replace('/','~')+'/'+paper[2]
    if(kind==='paper_version') return path
    if(kind==='paper_analysis'&&/^[a-f0-9-]{36}$/.test(id))
      return path+'?step=analysis&analysis='+id
  }
}

/** 引证展开同一份报告的实际证据。可用时再跳到入库原始记录。 */
function Citations({refs}:{refs:string[]}) {
  return <span className="citation-list">{refs.filter(ref=>/^E[0-9]{3}$/.test(ref)).map(ref=><button type="button" key={ref}
    aria-label={'查看证据 '+ref} onClick={()=>{
      const entry=document.getElementById('report-evidence-'+ref)
      if(entry instanceof HTMLDetailsElement) { entry.open=true;entry.querySelector('summary')?.focus();entry.scrollIntoView({block:'nearest'}) }
    }}>{ref}</button>)}</span>
}

function ReportEvidence({raw}:{raw:string}) {
  let rows:ReturnType<typeof evidenceRow>[]
  try { rows=list(evidenceRow)(object(JSON.parse(raw)).evidence) }
  catch { return <p className="notice">结构化证据无法展示，请展开技术详情核对存档。</p> }
  return <section className="report-section"><h3>实际发送的证据</h3>
    {rows.filter(row=>/^E[0-9]{3}$/.test(row.id)).map(row=><details className="report-evidence" id={'report-evidence-'+row.id} key={row.id}>
      <summary><span>{row.id}</span> {label(row.type)} · {row.scope}</summary>
      {typeof row.value.title==='string'&&<h4>{row.value.title}</h4>}
      <p>{row.limit}</p>
      {evidenceLink(row)&&<Link to={evidenceLink(row)!}>打开原始登记记录 →</Link>}
      <details><summary>原始摘录与版本</summary><p>{row.version} · <code>{row.record}</code></p>
        <pre className="research-text">{JSON.stringify(row.value,null,2)}</pre></details>
    </details>)}
  </section>
}

function Review({id,owner,fixed=''}:{id:string,owner?:string,fixed?:string}) {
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
  return <Result query={data}>{r=>r.entry.id!==id || owner && r.entry.resource!==owner
    ? <p role="alert" className="notice error">此评价报告不属于当前调查对象。</p>
    : <article className="evaluation-document">
    <header className="document-header"><small>{label(status.data?.active?status.data.stage:r.entry.status)}</small>
      <h2>科研价值报告</h2><p>{r.entry.actualModel ?? r.entry.requestedModel} · {new Date(r.entry.startedAt).toLocaleString()}</p>
      {fixed&&<p className="hint">{reportScope(r.evidence)===fixed?'报告使用当前固定的元数据。':
        '正在查阅历史评价。其原始元数据版本与当前固定选择不同或无法确认。'}</p>}
      {r.evaluation&&<div className="verdict"><h3>核心判断</h3><p>{r.evaluation.decision}</p></div>}
      <div className="actions"><a download={id+'.md'} href={'/api/v1/research/history/'+id+'?format=markdown'}>导出 Markdown</a>
        <KnowledgeActions kind="EVALUATION" identity={id} label="科研评价报告"/></div>
    </header>
    {r.entry.status==='pending'&&status.error instanceof ApiError&&status.error.status===404 &&
      <p className="notice">当前进程没有这项任务的状态。请以持久记录为准，稍后重新读取。</p>}
    {r.entry.diagnostic && <div className="notice error"><p>{r.entry.status==='invalid'
      ? '模型响应没有通过证据校验。这次记录无法保存为研究机会。' : label(r.entry.status)}</p>
      <p>{r.entry.status==='invalid'?'请核对下面的原始证据和研究范围。需要重试时，请返回证据准备、重新预览并确认。':
        '请先核对模型连接、用量或服务状态。若需要再次发起，请重新预览并确认。'}</p>
      <Link to="/ai">检查模型设置</Link>
      <details><summary>技术诊断</summary><p>{r.entry.diagnostic}</p></details></div>}
    {r.evaluation && <section className="report-section">
      <h3>研究机会</h3>{r.evaluation.opportunities.length===0 && <p>本次评价没有给出选题。</p>}
      {r.evaluation.opportunities.map((o,i)=><article key={i} className="research-opportunity">
        <header><small>{label(o.direction)} · {label(o.feasibility)}</small>
          <h4>{o.titleZh}</h4><p lang="en">{o.titleEn}</p></header>
        <div className="next-verification"><strong>下一项验证</strong><p>{o.next}</p></div>
        <div className="actions"><SaveOpportunity evaluation={id} position={i}/><Citations refs={o.refs}/></div>
        <dl><dt>研究背景与现实问题</dt><dd>{o.background} {o.problem}</dd>
          <dt>研究动机与预期贡献</dt><dd>{o.motivation} {o.contribution}</dd>
          <dt>主要困难与投入</dt><dd>{o.constraints}</dd></dl>
        {o.questions.map((q,j)=><details className="question-block" key={j}>
          <summary><span>RQ {j+1} · {label(q.feasibility)}</span> {q.question}</summary>
          <p>{q.why}</p>
          <dl><dt>分析单位</dt><dd>{q.unit}</dd><dt>覆盖范围</dt><dd>{q.coverage}</dd><dt>风险与待补证据</dt><dd>{q.risks}</dd></dl>
          <Citations refs={q.refs}/>
          {!!q.files.length&&<ul>{q.files.map(f=><li key={f.ref}><Citations refs={[f.ref]}/> 已有字段 {f.known.join('、') || '无'} · 待补字段 {f.missing.join('、') || '无'}</li>)}</ul>}
          {!!q.facts.length && <div className="data-table"><table><thead><tr><th>证据</th><th>指标位置</th><th>实际值</th></tr></thead>
            <tbody>{q.facts.map((f,k)=><tr key={k}><td><Citations refs={[f.ref]}/></td><td><code>{f.path}</code></td><td>{f.value==null?'未知':String(f.value)}</td></tr>)}</tbody>
          </table></div>}
        </details>)}
        <details><summary>实验设计与新颖性验证</summary>
          <dl><dt>步骤与比较</dt><dd>{o.design.steps}</dd><dt>清洗</dt><dd>{o.design.cleaning}</dd>
            <dt>抽样与标注</dt><dd>{o.design.sampling} {o.design.annotation}。种子 {o.design.seed}。</dd>
            <dt>统计方案</dt><dd>{o.design.statistics}</dd><dt>混杂与有效性</dt><dd>{o.design.confounding} {o.design.validity}</dd>
            <dt>已报告工作</dt><dd>{o.novelty.reported} <Citations refs={o.novelty.refs}/></dd>
            <dt>解释与区别</dt><dd>{o.novelty.interpretation}</dd><dt>待验证假设与空白</dt><dd>{o.novelty.hypothesis} {o.novelty.gap}</dd>
            <dt>检索词</dt><dd>{o.novelty.search.join('、')}</dd></dl>
        </details>
      </article>)}
      <details><summary>资源分类、完整评价维度及不确定性</summary>
        <ul>{r.evaluation.classification.map(c=><li key={c.type}><b>{label(c.type)}</b> · {c.inferred?'推断':'有资料依据'} · {c.reason} <Citations refs={c.refs}/></li>)}</ul>
        <ul>{r.evaluation.dimensions.map(d=><li key={d.dimension}><b>{label(d.dimension)} · {label(d.level)}</b> · {d.reason}。{d.uncertainty} <Citations refs={d.refs}/></li>)}</ul>
      </details>
    </section>}
    <ReportEvidence raw={r.evidence}/>
    <details className="report-technology"><summary>技术详情与完整证据快照</summary><p>{r.entry.resource} · {r.entry.version}</p>
      <p>{r.entry.provider} · {r.entry.requestedModel} · {r.entry.recipient}。请求 {r.entry.requests??'待确认'} 次，
        耗时 {r.entry.elapsedMillis??'未知'} 毫秒 · Token {typeof r.usage?.total_tokens==='number'?r.usage.total_tokens.toLocaleString():'未知'} · {r.entry.template}</p>
      <p>SHA-256 · {r.sha256}</p><a download={id+'.json'} href={'/api/v1/research/history/'+id}>导出原始 JSON</a>
      <pre className="research-text">{formatInput(r.evidence)}</pre></details>
  </article>}</Result>
}

/** 快照键按实际发送证据恢复，避免从可读标题比较版本。 */
function reportScope(evidence:string) {
  try {
    const saved=list(evidenceRow)(object(JSON.parse(evidence)).evidence).find(row=>row.type==='METADATA')
    const match=saved?.record.match(/^(?:resource_observation|metadata_snapshot):\d+\/(\d+(?:-\d+)?)$/)
    return match?'m'+match[1]:''
  } catch { return '' }
}

/** 数据、评价、研究计划留在同一对象的 URL 下。保留原独立的评价历史入口供跨资源检索。 */
export function InvestigationEvaluation({kind,id}:{kind:'resource'|'candidate',id:string}) {
  const [params,setParams]=useSearchParams()
  const owner=kind+':'+id
  const selected=params.get('report')??''
  const evidence=fixedEda(params.get('evidence'))
  const fixed=versionScope(kind,params).metadata
  const filter=new URLSearchParams({owner,page:params.get('evaluationPage')??'0'}).toString()
  const entries=useQuery({queryKey:['research-history',filter],queryFn:({signal})=>request('research/history?'+filter,history,{signal})})
  function change(key:string,value:string) {
    setParams(previous=>{
      const next=new URLSearchParams(previous);next.set('step','value')
      if(value) next.set(key,value);else next.delete(key)
      return next
    })
  }
  return <>
    {selected ? <>
      <button onClick={()=>change('report','')}>返回证据准备</button>
      <Review key={selected} id={selected} owner={owner} fixed={fixed}/>
    </> : <Prepare key={owner+':'+fixed+':'+evidence} owner={owner} evidence={evidence} fixed={fixed}
      onHistory={report=>change('report',report)}/>}
    <details className="panel research-history" open={selected?undefined:true}>
      <summary>当前对象的评价历史</summary>
      <Result query={entries}>{data=>data.entries.length?<ul>{data.entries.map(row=><li key={row.id}>
        <button onClick={()=>change('report',row.id)}>{new Date(row.startedAt).toLocaleString()} · {label(row.status)} · {row.requestedModel}</button>
      </li>)}</ul>:<p>此对象还没有评价记录。</p>}</Result>
      <div className="actions">
        <button disabled={+(params.get('evaluationPage')??0)<=0}
          onClick={()=>change('evaluationPage',String(+(params.get('evaluationPage')??0)-1))}>上一页评价</button>
        <button disabled={!entries.data?.hasNext}
          onClick={()=>change('evaluationPage',String(+(params.get('evaluationPage')??0)+1))}>下一页评价</button>
      </div>
    </details>
  </>
}

/** EDA 键仅包含服务生成的 UUID；真实归属由目录查询验证。 */
function fixedEda(source:string|null) {
  return source && /^d[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(source)?source:''
}

/** 历史通过 URL 恢复筛选与报告。只轮询正在运行的报告状态。 */
export function Research() {
  const [params,setParams]=useSearchParams()
  const owner=params.get('resource')??'',id=params.get('report')??''
  const evidence=fixedEda(params.get('evidence'))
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
    {id && <Review key={id} id={id} owner={valid?owner:undefined}/>}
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
