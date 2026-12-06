// 精确版本的分析入口和历史报告。打开页面只读，云端传输前确认模型及页码范围。
import { useLocation, useSearchParams } from 'react-router'
import { uuid } from '../api/knowledge'
import { KnowledgeActions } from '../components/KnowledgeActions'
import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { request } from '../api/client'
import { aiTask, coverage, entry, evidenceSummary, markdown, report, useAi } from '../api/analysis'
import { list } from '../api/decode'
import { useRead } from '../api/queries'
import { Operation, Problem, Result, time } from '../components/Common'
import { trackTask } from '../components/WorkTasks'

/** 先核对报告所属的论文版本，再提供正文、导出、收藏及可信页码。 */
function SavedReport({id,base,version,pages,pdf,onPage}:{
  id:string,base:string,version:number,pages:number,pdf:string|null,onPage:(n:number)=>void
}) {
  const detail=useRead('analyses/'+id,report)
  return <Result query={detail}>{r=>r.entry.id!==id||r.entry.baseId!==base||r.entry.version!==version
    ? <p className="notice error" role="alert">此报告不属于当前论文版本。请从该版本的分析历史打开报告。</p>
    : <article className="analysis-report"><h3>论文分析 · {coverage(r)}</h3>
    <p>{r.entry.actualModel ?? r.entry.requestedModel} · {time(r.entry.started)} · {r.entry.state}</p>
    <KnowledgeActions kind="PAPER_ANALYSIS" identity={id} label="论文分析"/>
    <p>{evidenceSummary(r)}</p>
    {r.pdf&&r.pdf!==pdf&&<p className="notice">当前缓存与这份报告使用的 PDF 指纹不同。请按报告输入快照复核原引文。</p>}
    {r.entry.state!=='分析成功'&&<p className="notice">请核对账户、用量和当前版本的材料。需要再次分析时，请先确认同一版本和发送范围。</p>}
    <p>原文片段匹配只表示文字出现。双栏、公式、图表、图片与脚注请对照 PDF。</p>
    <details><summary>模型、用量与输入快照</summary><p>{r.provider} / {r.entry.requestedModel} · {r.template}</p>
      <p>输入 SHA-256 {r.hash}</p><p>PDF {r.pdf} · {r.parser}</p><pre className="page-text">{r.input}</pre>
      {!!Object.keys(r.usage).length && <pre>{JSON.stringify(r.usage,null,2)}</pre>}</details>
    <button onClick={()=>{
      const url=URL.createObjectURL(new Blob([markdown(r)],{type:'text/markdown;charset=utf-8'}))
      const a=document.createElement('a');a.href=url;a.download='research-radar-'+id+'.md';a.click()
      setTimeout(()=>URL.revokeObjectURL(url),1000)
    }}>导出 Markdown</button>
    {r.claims.map((c,i)=><section className="analysis-claim" key={i}><h4>{c.section} <small>{c.kind}</small></h4><p>{c.statement}</p>
      {c.quote && <blockquote>{c.quote}</blockquote>}<p>{c.verification} {r.pdf&&r.pdf===pdf&&Number.isSafeInteger(c.page) && c.page>0 && c.page<=pages
        && <button onClick={()=>onPage(c.page)}>查看第 {c.page} 页原文</button>}</p></section>)}</article>}</Result>
}
export function PaperAnalysisPanel({path,base,version,pages,pdf,onPage}:{
  path:string,base:string,version:number,pages:number,pdf:string|null,onPage:(n:number)=>void
}) {
  const ai=useAi(),[first,setFirst]=useState(1),[last,setLast]=useState(pages || 1),[partial,setPartial]=useState(false)
  const [offset,setOffset]=useState(0)
  const task=ai.data?.task
  const [params,setParams]=useSearchParams()
  const client=useQueryClient()
  const location=useLocation()
  const linked=params.get('analysis')??''
  const selected=uuid(linked)?linked:''
  const pending=params.get('analysisJob')??''
  const relevant=task?.baseId===base && task.version===version ? task : null
  // 以任务终态为缓存键的一部分，即使从别页回来也会读到已提交的新记录。
  const history=useQuery({queryKey:['analysis-history',path,offset,relevant?.id,relevant?.state],
    queryFn:({signal})=>request(path+'/analyses?offset='+offset,list(entry),{signal}),retry:false})
  const start=useMutation({retry:false,mutationFn:(endpoint:string)=>request(endpoint,aiTask,{method:'POST',status:202}),
    onSuccess:data=>{
      const back=new URLSearchParams(location.search)
      back.set('step','analysis');back.set('analysisJob',data.id)
      trackTask({id:data.id,kind:'paper',action:'论文分析',target:base+'v'+version,
        href:location.pathname+'?'+back,record:'analyses/'+data.id})
      setParams(previous=>{
      const next=new URLSearchParams(previous)
      next.set('analysisJob',data.id)
      return next
      },{replace:true,preventScrollReset:true})
    },
    onSettled:()=>ai.refetch()})
  const settled = useQuery({queryKey:['paper-job-report',pending,relevant?.state],
    enabled:uuid(pending)&&!(relevant?.id===pending&&relevant.active), retry:false,
    queryFn:({signal})=>request('analyses/'+pending,report,{signal}),
    refetchInterval:q=>q.state.data&&q.state.data.entry.ended===null?1000:false})
  const completed=settled.data?.entry
  const saved=!!completed?.ended&&completed.id===pending&&completed.baseId===base&&completed.version===version
  useEffect(()=>{
    if(!saved) return
    void client.invalidateQueries({queryKey:['paper-versions',path+'/analysis-version']})
    setParams(previous=>{
      if(previous.get('analysisJob')!==pending) return previous
      const next=new URLSearchParams(previous)
      next.set('analysis',pending)
      next.delete('analysisJob')
      return next
    },{replace:true,preventScrollReset:true})
    document.getElementById('paper-analysis-result')?.scrollIntoView({block:'start'})
  },[client,path,pending,saved,setParams])
  function openReport(id:string) {
    setParams(previous=>{
      const next=new URLSearchParams(previous)
      next.set('analysis',id)
      next.delete('analysisJob')
      return next
    },{preventScrollReset:true})
  }
  const blocked=!ai.data?.enabled || !ai.data.session.permitted || !ai.data.session.selection || !!task?.active || start.isPending || !history.isSuccess
  const blockedReason=!ai.data ? '正在核对模型连接。' : !ai.data.enabled ? '当前是只读工作台。'
    : !ai.data.session.permitted ? '请在设置中连接并授权模型。' : !ai.data.session.selection ? '请在设置中选择模型。'
    : task?.active ? '已有推理任务在运行。' : !history.isSuccess ? '请先重新读取该版本的分析历史。' : ''
  function confirmAnalysis(mode:string) {
    const range=mode==='abstract'?'摘要与版本元数据':partial?'部分正文第 '+first+'–'+last+' 页及元数据':'全部 '+pages+' 页正文及元数据'
    const settings=ai.data
    if(!settings) return
    // 弹窗与提交使用同一份已渲染的选择快照，用户必须明确本次材料的接收方。
    const {service,session}=settings
    const endpoint=path+'/analyses/'+mode+'/'+(mode==='full' && partial?first:0)+'/'+(mode==='full' && partial?last:0)+'/'+session.choice
    if(confirm(session.account+'。将 '+base+'v'+version+' 的'+range+'发送给 '+service.recipient+'，使用 '+service.label+' / '+session.selection+'，消耗'+service.billing+(service.localTimeout?'。回环服务可能转发，请核对执行位置。':'')+'，开始分析？')) start.mutate(endpoint)
  }
  return <section className="panel padded ai-panel" id="investigation-analysis"><h2>科研分析</h2><p><Link to="/ai">AI 模型</Link> · {ai.data?.service.label} / {ai.data?.session.selection || '请先选择模型'} · {ai.data?.service.billing}{ai.data?.service.localTimeout && <> · 接收方 {ai.data.service.recipient} · {ai.data.service.protocol}</>}</p>
    {pages>0 && <label className="inline-check"><input type="checkbox" checked={partial} onChange={e=>setPartial(e.target.checked)}/>选择部分正文</label>}
    {partial && <div><label>起始页 <input type="number" min={1} max={pages} value={first} onChange={e=>setFirst(Number(e.target.value))}/></label>
      <label>结束页 <input type="number" min={first} max={pages} value={last} onChange={e=>setLast(Number(e.target.value))}/></label></div>}
    <div className="actions"><button disabled={blocked} onClick={()=>confirmAnalysis('abstract')}>分析摘要</button>
    <button className="primary-action" disabled={blocked || !pages || partial && (first<1 || last<first || last>pages)}
      onClick={()=>confirmAnalysis('full')}>分析全文</button></div>
    {blockedReason && <p className="hint">{blockedReason}</p>}
    {!pages && <p>请先在「全文证据」中获取并核验该版本全文。</p>}
    {relevant && <Operation action="论文分析" target={base+'v'+version} stage={relevant.state}
      active={relevant.active} elapsed={relevant.active?null:relevant.elapsedMillis} id={relevant.id}/>}
    {start.isError && <Problem error={start.error}/>}
    <h3>历史分析</h3><Result query={history}>{rows=><>{!rows.length && <p>该版本暂无分析记录。</p>}
      {rows.map(r=><p key={r.id}><button aria-pressed={selected===r.id} onClick={()=>openReport(r.id)}>{time(r.started)} · {r.mode==='abstract'?'摘要':'正文'} · {r.state} · {r.provider}</button></p>)}
      {offset>0 && <button onClick={()=>setOffset(offset-20)}>上一组记录</button>}
      {rows.length===20 && <button onClick={()=>setOffset(offset+20)}>下一组记录</button>}</>}</Result>
    <div id="paper-analysis-result">{selected && <SavedReport id={selected} base={base} version={version} pages={pages} pdf={pdf} onPage={onPage}/>}</div></section>
}
