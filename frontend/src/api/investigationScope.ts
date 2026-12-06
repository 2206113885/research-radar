// 版本地址规范化由详情、清单和阶段状态共用。切换版本清除旧选择，原历史仍可重新打开。
export const versionStates:Record<string,string>={CURRENT:'当前版本已有分析',OTHER:'其他版本已有分析',
  UNKNOWN:'已有分析，版本无法确认',NONE:'当前版本未分析'}

type Kind='candidate'|'resource'
export function versionScope(kind:Kind,params:URLSearchParams) {
  const field=kind==='candidate'?'snapshot':'observation'
  const id=params.get(field)??''
  return {field,id,metadata:id?'m'+id.replace(':','-'):'',
    segment:id?'/'+field+'/'+id.replace(':','/'):'',query:id?new URLSearchParams({[field]:id}).toString():''}
}

/** 已接纳任务的回程地址独立保留。用户主动切换版本只清理当前页面中的归属。 */
export function switchScope(params:URLSearchParams,field:'snapshot'|'observation',id:string) {
  const next=new URLSearchParams(params)
  for (const key of ['observation','snapshot','historyPage','data','dataJob','report','evidence',
    'evidenceVersion','evidenceKeys','evaluationPage','relationJob']) next.delete(key)
  if(id) next.set(field,id)
  return '?'+next
}
