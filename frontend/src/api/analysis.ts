// 模型设置和论文报告的运行时契约。只传递目录、状态与科研字段。
import { useQuery } from '@tanstack/react-query'
import { bool, dict, list, nullable, num, shape, str } from './decode'
import { request } from './client'
export const aiTask = shape({id:str,provider:str,requestedModel:str,baseId:str,version:num,state:str,active:bool,requests:num,elapsedMillis:num,
  terminalEvent:nullable(str),actualModel:nullable(str),usage:dict(num)})
const service=shape({id:str,label:str,auth:str,recipient:str,billing:str,variable:str,inputBytes:num,responseBytes:num,outputTokens:nullable(num),protocol:str,localTimeout:nullable(num),textBytes:nullable(num),runtimeWindow:nullable(num)})
export const settings = shape({enabled:bool,service,services:list(service),catalog:str,models:list(shape({slug:str,name:str,contextWindow:nullable(num),maxOutputTokens:nullable(num)})),task:nullable(aiTask),
  session:shape({configured:bool,choice:str,account:str,connected:bool,registered:bool,waiting:bool,permitted:bool,notice:str,selection:str})})
export const entry = shape({id:str,provider:str,baseId:str,version:num,mode:str,started:str,ended:nullable(str),state:str,model:str,requestedModel:str,actualModel:nullable(str)})
export const report = shape({entry,provider:str,template:str,hash:nullable(str),pdf:nullable(str),parser:nullable(str),
  first:num,last:num,total:num,usage:dict(num),input:nullable(str),
  claims:list(shape({section:str,kind:str,statement:str,page:num,quote:str,verification:str}))})
/** 轮询只读状态；写操作都由用户动作启动且关闭自动重试。 */
export function useAi() {
  return useQuery({queryKey:['ai'],queryFn:({signal})=>request('ai',settings,{signal}),
    refetchInterval:q=>q.state.data?.task?.active || q.state.data?.session.waiting ? 800 : false})
}
export function coverage(r:ReturnType<typeof report>) {
  if(r.entry.mode==='abstract') return '指定版本摘要与元数据'
  if(!r.total) return '尚无已登记输入'
  const scope = r.first===1 && r.last===r.total ? '完整正文' : '部分正文'
  return scope+' · 物理页 '+r.first+'–'+r.last+' / '+r.total
}
/** 仅从已保存的逐条校验结果计数。失败任务没有可供评阅的结构化报告。 */
export function evidenceSummary(r:ReturnType<typeof report>) {
  if(r.entry.state!=='分析成功') return '尚无通过结构校验的报告'
  const facts=r.claims.filter(c=>c.kind==='作者事实')
  const matched=facts.filter(c=>c.verification==='原文片段匹配').length
  const unchecked=r.claims.filter(c=>c.verification==='引文未核实').length
  const unknown=r.claims.filter(c=>c.kind==='未知').length
  return '结构校验通过 · 作者事实 '+facts.length+' 项，其中原文片段匹配 '+matched+' 项 · 全部条目中引文未核实 '+unchecked+' 项，未知 '+unknown+' 项'
}
export function markdown(r:ReturnType<typeof report>) {
  // 引文和模型文本均以缩进文字块导出，避免原文被 Markdown 阅读器解释成嵌入内容。
  const literal=(s:string)=>s.split(/\r\n|\r|\n/).map(line=>'    '+line).join('\n')
  return ['# 论文分析报告',r.entry.baseId+'v'+r.entry.version,coverage(r),
    '状态 · '+r.entry.state,evidenceSummary(r),'请求模型 · '+r.provider+' / '+r.entry.requestedModel,'响应报告的模型 · '+(r.entry.actualModel??'未知'),'模板 · '+r.template,
    '任务 · '+r.entry.id,'时间 · '+r.entry.started+' — '+(r.entry.ended??'待确认'),
    '输入 SHA-256 · '+(r.hash??'未知'),'PDF SHA-256 · '+(r.pdf??'不适用'),'解析器 · '+(r.parser??'不适用'),
    'Token 用量 · '+(Object.keys(r.usage).length?JSON.stringify(r.usage):'未知'),
    '原文片段匹配仅核对文字是否出现。研究解释须人工复核，PDFBox 对双栏、图表、公式、图片和脚注的提取有限。',
    ...r.claims.flatMap(c=>['## '+c.section+' · '+c.kind,literal(c.statement),
      (c.page?'物理页 '+c.page+' · ':'')+c.verification,literal(c.quote)])].join('\n\n')+'\n'
}
