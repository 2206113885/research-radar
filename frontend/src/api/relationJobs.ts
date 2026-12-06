// 关联页面与全局任务中心共用持久结果及其状态语义。
import { bool, list, nullable, num, shape, str } from './decode'

const attempt=shape({url:str,status:str})
const work=shape({kind:str,identifier:str,title:str,url:str,stableId:str})
const result=shape({state:str,message:str,query:str,attempts:list(attempt),works:list(work),added:num})
export const relationEvent=shape({id:str,action:str,source:str,edgeId:nullable(num),finishedAt:str,result})
export const relationJob=shape({active:bool,event:nullable(relationEvent),failure:str})

/** 结果状态与保存状态分开。已保存的错误记录不视为操作成功。 */
export function relationOutcome(job:ReturnType<typeof relationJob>) {
  if(job.active) return '正在执行'
  if(!job.event) return '结果待确认'
  const {state,attempts}=job.event.result
  if(state==='FAILED'||state==='INVALID') return '执行失败'
  if(['UNAVAILABLE','UNVERIFIED','CONFLICT'].includes(state) || attempts.some(a=>/HTTP [45]\d\d/.test(a.status)))
    return '有限结果'
  return '成功'
}
