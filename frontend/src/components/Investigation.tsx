// 资源调查步骤只导航或展开当前对象的内容。开始抓取、分析或发送模型仍需用户操作。
import { useLocation, useSearchParams } from 'react-router'
import { useEffect } from 'react'
import { bool, list, shape, str } from '../api/decode'
import { useRead } from '../api/queries'

/** 同页步骤写入 URL；刷新可恢复调查位置，具体报告和版本继续使用原有身份键。 */
export function Investigation({kind, id, version=0, fullText = false}: {
  kind: 'candidate'|'resource'|'paper', id: string, version?: number, fullText?: boolean
}) {
  const [params, setParams] = useSearchParams()
  const { pathname } = useLocation()
  const selected = params.get('step') ?? 'overview'
  const paper = kind==='paper'
  const dataStep = paper ? 'fulltext' : 'data'
  const resourceKey=kind+'/'+encodeURIComponent(id)
  const links=useRead('relations/nodes/'+resourceKey+'/'+version,shape({rows:list(value=>value),active:bool}))
  const data=useRead('data-analysis/'+resourceKey,shape({history:shape({reports:list(shape({status:str})),files:list(value=>value)})}),!paper)
  const value=useRead('research/history?'+new URLSearchParams({owner:kind+':'+id}),
    shape({entries:list(shape({status:str}))}),!paper)
  const studiesStatus=links.isError ? '读取失败' : links.isPending ? '读取中'
    : links.data?.rows.length ? '有关联证据' : '尚无关联'
  const dataStatus=data.isError ? '读取失败' : data.isPending ? '读取中'
    : data.data?.history.reports.some(row=>row.status==='complete'||row.status==='limited') ? '已有分析报告'
    : data.data?.history.files.length ? '可执行分析' : '先检查文件'
  const evaluationStatus=value.isError ? '读取失败' : value.isPending ? '读取中'
    : value.data?.entries.some(row=>row.status==='pending') ? '结果待确认'
    : value.data?.entries.some(row=>row.status==='validated') ? '已有评价'
    : value.data?.entries.length ? '查看未通过记录' : '可预览证据'
  const steps = [
    ['overview','资源概览','已收录'],
    ['studies','论文与相关研究',studiesStatus],
    [dataStep,paper?'全文与原文':'数据与分析',paper?(fullText?'正文可用':'尚未获取'):dataStatus],
    [paper?'analysis':'value',paper?'科研分析':'科研价值评价',paper?'提交需确认':evaluationStatus],
    ['plan','研究计划','收藏与项目']
  ] as const
  useEffect(()=>{
    if (selected==='overview') return
    document.getElementById('investigation-'+selected)?.scrollIntoView({block:'start'})
  },[pathname,selected])
  return <nav className="investigation-nav" aria-label="调查步骤">
    {steps.map(([key,title,status])=><a key={key} href={'#investigation-'+key} aria-current={selected===key?'step':undefined}
      onClick={event=>{
        event.preventDefault()
        setParams(previous=>{
          const next = new URLSearchParams(previous)
          if (key==='overview') next.delete('step')
          else next.set('step',key)
          return next
        },{preventScrollReset:true})
        document.getElementById('investigation-'+key)?.scrollIntoView({block:'start'})
      }}>
      <span>{title}</span>
      <small>{status}</small>
    </a>)}
  </nav>
}
