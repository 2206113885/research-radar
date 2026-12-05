// 精确版本的分析入口和历史报告。打开页面只读，云端传输前确认模型及页码范围。
import { useSearchParams } from 'react-router'
import { uuid } from '../api/knowledge'
import { KnowledgeActions } from '../components/KnowledgeActions'
import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { useMutation, useQuery } from '@tanstack/react-query'
import { request } from '../api/client'
import { aiTask, coverage, entry, evidenceSummary, markdown, report, useAi } from '../api/analysis'
import { list } from '../api/decode'
import { useRead } from '../api/queries'
import { Operation, Problem, Result, time } from '../components/Common'

/** 下载库内报告的可读副本。引用跳转交给原有版本页面的页码控件。 */
function SavedReport({id,onPage}:{id:string,onPage:(n:number)=>void}) {
  const detail=useRead('analyses/'+id,report)
  return <Result query={detail}>{r=><article className="analysis-report"><h3>{r.entry.baseId}v{r.entry.version} · {coverage(r)}</h3>
    <p>请求模型 · {r.provider} / {r.entry.requestedModel} · {time(r.entry.started)} · {r.entry.state}</p>
    <p>响应报告的模型 · {r.entry.actualModel ?? '未知'}</p>
    <p>模板 {r.template} · Token 用量 {typeof r.usage.total_tokens === 'number' ? r.usage.total_tokens.toLocaleString() : '未知'}</p>
    {!!Object.keys(r.usage).length && <details><summary>查看用量明细</summary><pre>{JSON.stringify(r.usage,null,2)}</pre></details>}
    <p>{evidenceSummary(r)}</p>
    <p>原文片段匹配只表示文字出现。双栏、公式、图表、图片与脚注请对照 PDF。</p>
    <details><summary>核对输入快照与指纹</summary><p>输入 SHA-256 {r.hash}</p><p>PDF {r.pdf} · {r.parser}</p><pre className="page-text">{r.input}</pre></details>
    <button onClick={()=>{
      const url=URL.createObjectURL(new Blob([markdown(r)],{type:'text/markdown;charset=utf-8'}))
      const a=document.createElement('a');a.href=url;a.download='research-radar-'+id+'.md';a.click()
      setTimeout(()=>URL.revokeObjectURL(url),1000)
    }}>导出 Markdown</button>
    {r.claims.map((c,i)=><section className="analysis-claim" key={i}><h4>{c.section} <small>{c.kind}</small></h4><p>{c.statement}</p>
      {c.quote && <blockquote>{c.quote}</blockquote>}<p>{c.verification} {c.page>0 && <button onClick={()=>onPage(c.page)}>查看第 {c.page} 页原文</button>}</p></section>)}</article>}</Result>
}
export function PaperAnalysisPanel({path,base,version,pages,onPage}:{path:string,base:string,version:number,pages:number,onPage:(n:number)=>void}) {
  const ai=useAi(),[first,setFirst]=useState(1),[last,setLast]=useState(pages || 1),[partial,setPartial]=useState(false)
  const [offset,setOffset]=useState(0)
  const task=ai.data?.task
  const [params,setParams]=useSearchParams()
  const linked=params.get('analysis')??''
  const selected=uuid(linked)?linked:''
  const pending=params.get('analysisJob')??''
  const relevant=task?.baseId===base && task.version===version ? task : null
  // 以任务终态为缓存键的一部分，即使从别页回来也会读到已提交的新记录。
  const history=useQuery({queryKey:['analysis-history',path,offset,relevant?.id,relevant?.state],
    queryFn:({signal})=>request(path+'/analyses?offset='+offset,list(entry),{signal}),retry:false})
  const start=useMutation({retry:false,mutationFn:(endpoint:string)=>request(endpoint,aiTask,{method:'POST',status:202}),
    onSuccess:data=>setParams(previous=>{
      const next=new URLSearchParams(previous)
      next.set('analysisJob',data.id)
      return next
    },{replace:true,preventScrollReset:true}),
    onSettled:()=>ai.refetch()})
  const saved=uuid(pending)&&history.data?.some(row=>row.id===pending&&row.state==='分析成功')
  useEffect(()=>{
    if(!saved) return
    setParams(previous=>{
      if(previous.get('analysisJob')!==pending) return previous
      const next=new URLSearchParams(previous)
      next.set('analysis',pending)
      next.delete('analysisJob')
      return next
    },{replace:true,preventScrollReset:true})
    document.getElementById('paper-analysis-result')?.scrollIntoView({block:'start'})
  },[pending,saved,setParams])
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
    {pages>0 && <label><input type="checkbox" checked={partial} onChange={e=>setPartial(e.target.checked)}/>选择部分正文</label>}
    {partial && <div><label>起始页 <input type="number" min={1} max={pages} value={first} onChange={e=>setFirst(Number(e.target.value))}/></label>
      <label>结束页 <input type="number" min={first} max={pages} value={last} onChange={e=>setLast(Number(e.target.value))}/></label></div>}
    <div className="actions"><button disabled={blocked} onClick={()=>confirmAnalysis('abstract')}>分析摘要</button>
    <button disabled={blocked || !pages || partial && (first<1 || last<first || last>pages)} onClick={()=>confirmAnalysis('full')}>分析全文</button></div>
    {blockedReason && <p className="hint">{blockedReason}</p>}
    {!pages && <p>请先在「全文证据」中获取并核验该版本全文。</p>}
    {relevant && <Operation action="论文分析" target={base+'v'+version} stage={relevant.state}
      active={relevant.active} elapsed={relevant.active?null:relevant.elapsedMillis} id={relevant.id}/>}
    {start.isError && <Problem error={start.error}/>}
    <h3>历史分析</h3><Result query={history}>{rows=><>{!rows.length && <p>该版本暂无分析记录。</p>}
      {rows.map(r=><p key={r.id}><button aria-pressed={selected===r.id} onClick={()=>openReport(r.id)}>{time(r.started)} · {r.mode==='abstract'?'摘要':'正文'} · {r.state} · {r.provider}</button></p>)}
      {offset>0 && <button onClick={()=>setOffset(offset-20)}>上一组记录</button>}
      {rows.length===20 && <button onClick={()=>setOffset(offset+20)}>下一组记录</button>}</>}</Result>
    <div id="paper-analysis-result">{selected && <><KnowledgeActions kind="PAPER_ANALYSIS" identity={selected} label="论文分析"/><SavedReport id={selected} onPage={onPage}/></>}</div></section>
}
