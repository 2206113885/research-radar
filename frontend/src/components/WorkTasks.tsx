// 全局任务页签合并持久扫描与本浏览器已接纳的任务。只记录业务键和回程地址，不保存证据内容。
import { useEffect, useRef, useSyncExternalStore } from 'react'
import { useQueries, useQueryClient } from '@tanstack/react-query'
import { Link } from 'react-router'
import { ApiError, request } from '../api/client'
import { aiTask } from '../api/analysis'
import { bool, nullable, num, object, shape, str } from '../api/decode'
import { refreshHistory } from '../api/queries'
import { relationJob, relationOutcome } from '../api/relationJobs'
import { activeScan, scanStates, useScanHistory } from '../pages/ScanConsole'

type TaskKind='data'|'research'|'paper'|'pdf'|'relation'
type Ticket={id:string,kind:TaskKind,action:string,target:string,href:string,record:string}
const key='radar-work-tasks-v1'
const changed=new EventTarget()
let saved:Ticket[]=load()
function load():Ticket[] {
  try {
    const rows:unknown=JSON.parse(sessionStorage.getItem(key)??'[]')
    if(!Array.isArray(rows)) return []
    return rows.filter(row=>row&&typeof row.id==='string'&&['data','research','paper','pdf','relation'].includes(row.kind)
      && typeof row.action==='string'&&typeof row.target==='string'&&typeof row.record==='string'
      && typeof row.href==='string'&&/^\/(papers|candidates|resources|research|literature)(?:\/|\?|$)/.test(row.href)).slice(0,6)
  } catch { return [] }
}
function subscribe(callback:()=>void) {
  changed.addEventListener('tasks',callback)
  return ()=>changed.removeEventListener('tasks',callback)
}
const snapshot=()=>saved

/** 只有成功接纳用户动作后登记任务。重复记录同一任务时保留最新入口。 */
export function trackTask(ticket:Ticket) {
  saved=[ticket,...saved.filter(row=>row.id!==ticket.id)].slice(0,6)
  try { sessionStorage.setItem(key,JSON.stringify(saved)) } catch { /* 会话存储不可用时仍可跨本次导航。 */ }
  changed.dispatchEvent(new Event('tasks'))
}

const dataTask=shape({active:bool,action:str,failure:str,elapsedMillis:nullable(num)})
const researchTask=shape({active:bool,stage:str})
const paperEntry=shape({entry:shape({state:str})})
const paperTask=shape({task:nullable(shape({active:bool,stage:str,elapsedMillis:nullable(num)})),
  detail:shape({integrity:str,evidence:nullable(shape({state:str}))})})
const researchEntry=shape({entry:shape({status:str,elapsedMillis:nullable(num)})})
const labels:Record<string,string>={accepted:'已接纳',inference:'正在推理',validation:'正在校验',
  pending:'结果待确认',validated:'结构校验通过',failed:'执行失败',invalid:'输出校验失败',unconfirmed:'保存待确认'}

/** 进程终态仍可追溯到登记记录。缺少持久结果的 404 只能记为待核对。 */
async function state(row:Ticket,signal:AbortSignal):Promise<{active:boolean,stage:string,stored?:boolean,ms?:number|null}> {
  if(row.kind==='relation') {
    try {
      const job=await request('relations/jobs/'+row.id,relationJob,{signal})
      return {active:job.active,stage:relationOutcome(job),stored:!!job.event}
    } catch(error) {if(!(error instanceof ApiError)||error.status!==404) throw error;return {active:false,stage:'结果待确认'}}
  }
  if(row.kind==='pdf') {
    const result=await request(row.record,paperTask,{signal})
    return result.task?{active:result.task.active,stage:result.task.stage,ms:result.task.elapsedMillis}
      : {active:false,stage:result.detail.integrity?'缓存需核验':result.detail.evidence?.state??'结果待确认'}
  }
  if(row.kind==='paper') {
    const current=(await request('ai',shape({task:nullable(aiTask)}),{signal})).task
    if(current?.id===row.id&&current.active) return {active:true,stage:current.state,ms:current.elapsedMillis}
    try {return {active:false,stage:(await request(row.record,paperEntry,{signal})).entry.state}}
    catch(error) {if(!(error instanceof ApiError)||error.status!==404) throw error;return {active:false,stage:'结果待确认'}}
  }
  if(row.kind==='research') {
    try {
      const result=await request('research/jobs/'+row.id,researchTask,{signal})
      if(result.active) return {active:true,stage:labels[result.stage]??result.stage}
    } catch(error) {if(!(error instanceof ApiError)||error.status!==404) throw error}
    const {entry}=await request(row.record,researchEntry,{signal})
    return {active:false,stage:labels[entry.status]??entry.status,stored:true,ms:entry.elapsedMillis}
  }
  let elapsed:number|null=null
  try {
    const result=await request('data-analysis/jobs/'+row.id,dataTask,{signal})
    if(result.active||result.failure) return {active:result.active,stage:result.active?'正在处理':'执行失败',ms:result.elapsedMillis}
    elapsed=result.elapsedMillis
  } catch(error) {if(!(error instanceof ApiError)||error.status!==404) throw error}
  try {
    const record=await request(row.record,object,{signal})
    const stage=row.record.includes('/reports/')?profileStage(record.analysis)
      : Array.isArray(record.limits)&&record.limits.length>0?inspectionStage(record):'成功'
    return {active:false,stage,stored:true,ms:elapsed}
  }
  catch(error) {if(!(error instanceof ApiError)||error.status!==404) throw error;return {active:false,stage:'结果待确认'}}
}

/** 先检查分析终态，再显示持久化标签，避免把可读取的失败报告标为成功。 */
function profileStage(analysis:unknown) {
  const status=object(analysis).status
  return status==='failed'?'分析失败':status==='limited'?'有限分析':status==='complete'?'成功':'结果待确认'
}

function inspectionStage(record:Record<string,unknown>) {
  const limits=Array.isArray(record.limits)?record.limits:[]
  return record.revision===''&&limits.some(note=>typeof note==='string'&&note.startsWith('清单未完整取得'))
    ?'执行失败':'有限结果'
}

/** 同一订阅覆盖所有路由，扫描终态刷新库中的候选、论文、仓库和简报读取。 */
export function WorkTasks() {
  const scans=useScanHistory(),client=useQueryClient()
  const tickets=useSyncExternalStore(subscribe,snapshot)
  const tasks=useQueries({queries:tickets.map(row=>({queryKey:['work-task',row.kind,row.id],retry:false,
    queryFn:({signal}:{signal:AbortSignal})=>state(row,signal),
    refetchInterval:(query:{state:{data?:Awaited<ReturnType<typeof state>>}})=>query.state.data?.active?1400:false}))})
  const latest=scans.data?.items[0]
  const fingerprint=latest?latest.id+':'+latest.state:''
  const previous=useRef<string|undefined>(undefined)
  useEffect(()=>{
    if(!scans.isSuccess) return
    if(previous.current!==undefined && previous.current!==fingerprint && latest && !activeScan(latest)) {
      void refreshHistory(client)
      for(const key of ['papers','resources']) void client.invalidateQueries({queryKey:[key]})
    }
    previous.current=fingerprint
  },[client,fingerprint,latest,scans.isSuccess])
  const current=scans.data?.items.find(activeScan)
  const visible=current??latest
  const count=Number(!!current)+tasks.filter(task=>task.data?.active).length
  return <details className="work-tasks">
    <summary>任务中心{count>0&&<span>{count} 项执行中</span>}</summary>
    <div className="work-tasks-list">
      {visible&&<Link to={'/scan-console?task='+visible.id}><strong>自主扫描</strong><span>
        {visible.steps.map(row=>row.label).join('、')} · {scanStates[visible.state]??visible.state}</span></Link>}
      {scans.isError&&<p>扫描状态暂不可读。请打开控制台重新读取。</p>}
      {tickets.map((row,index)=>{
        const item=tasks[index]
        return <Link key={row.id} to={row.href}><strong>{row.action}</strong><span>{row.target} · {item?.isError?'读取失败，请打开任务核对':
          item?.data?.stage??'正在读取'}{item?.data?.stored&&' · 持久记录已登记'}
          {item?.data?.ms!=null&&' · '+(item.data.ms/1000).toFixed(1)+' 秒'}</span></Link>
      })}
      {!visible&&!tickets.length&&!scans.isError&&<p>暂无任务。发起操作后可在这里查看。</p>}
      <Link to="/scan-console">打开自主扫描控制台 →</Link>
    </div>
  </details>
}
