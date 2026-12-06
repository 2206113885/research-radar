// 调查空间按 URL 挂载一个阶段。历史版本、证据和任务键在切换阶段时保留。
import { Link, useSearchParams } from 'react-router'
import type { ReactNode } from 'react'
import { bool, list, shape, str } from '../api/decode'
import { useRead } from '../api/queries'
import { versionScope, versionStates } from '../api/investigationScope'

type Step = 'overview' | 'studies' | 'data' | 'fulltext' | 'analysis' | 'value' | 'plan'

/** 每个阶段拥有自己的内容。摘要只读取已提交记录，下载及推理仍由用户发起。 */
export function Investigation({kind, id, version=0, fullText=false, children}: {
  kind: 'candidate'|'resource'|'paper', id: string, version?: number, fullText?: boolean,
  children: Partial<Record<Step,ReactNode>>
}) {
  const [params] = useSearchParams()
  const paper = kind==='paper'
  const dataStep = paper ? 'fulltext' : 'data'
  const resourceKey=kind+'/'+encodeURIComponent(id)
  const scope=paper?'':versionScope(kind,params).query
  const links=useRead('relations/nodes/'+resourceKey+'/'+version,shape({rows:list(value=>value),active:bool}))
  const data=useRead('data-analysis/'+resourceKey+(scope?'?'+scope:''),shape({history:shape({analysisVersion:str})}),!paper)
  const analysis=useRead('paper-versions/'+encodeURIComponent(id)+'/'+version+'/analysis-version',shape({analysisVersion:str}),paper)
  const value=useRead('research/history?'+new URLSearchParams({owner:kind+':'+id}),
    shape({entries:list(shape({status:str}))}),!paper)
  const studiesStatus=links.isError ? '读取失败' : links.isPending ? '读取中'
    : links.data?.active?'正在核对':links.data?.rows.length ? '有关联证据' : '尚无关联'
  const dataStatus=data.isError ? '读取失败' : data.isPending ? '读取中'
    : versionStates[data.data?.history.analysisVersion??'']??'无法确认版本'
  const paperStatus=analysis.isError?'读取失败':analysis.isPending?'读取中':
    versionStates[analysis.data?.analysisVersion??'']??'无法确认版本'
  const evaluationStatus=value.isError ? '读取失败' : value.isPending ? '读取中'
    : value.data?.entries.some(row=>row.status==='pending') ? '结果待确认'
    : value.data?.entries.some(row=>row.status==='validated') ? '有评价历史'
    : value.data?.entries.length ? '查看未通过记录' : '可预览证据'
  const steps: ReadonlyArray<readonly [Step,string,string]> = [
    ['overview','资源概览','已收录'],
    ['studies','论文与相关研究',studiesStatus],
    [dataStep,paper?'全文与原文':'数据与分析',paper?(fullText?'正文可用':'尚未获取'):dataStatus],
    [paper?'analysis':'value',paper?'科研分析':'科研价值评价',paper?paperStatus:evaluationStatus],
    ['plan','研究计划','收藏与项目']
  ]
  const inferred = paper ? params.has('page')?'fulltext':params.has('analysis')||params.has('analysisJob')?'analysis':'overview'
    : params.has('report')||params.has('evidence')?'value':params.has('data')||params.has('dataJob')?'data':'overview'
  const selected = steps.find(([step])=>step===(params.get('step') ?? inferred))?.[0] ?? 'overview'
  const position=steps.findIndex(([step])=>step===selected)
  const next=steps[position+1]
  const to=(step:Step)=>'?'+new URLSearchParams([...params.entries()].filter(([name])=>name!=='step').concat([['step',step]]))
  return <div className="investigation-layout">
    <aside className="investigation-sidebar">
      <nav className="investigation-nav" aria-label="调查步骤">
        {steps.map(([key,title,status])=><Link key={key} to={to(key)} aria-current={selected===key?'step':undefined}>
          <span>{title}</span><small>{status}</small>
        </Link>)}
      </nav>
      <details className="investigation-evidence"><summary>证据摘要</summary>
        <dl><dt>关联</dt><dd>{studiesStatus}</dd>
          <dt>{paper?'全文':'数据分析'}</dt><dd>{paper?(fullText?'正文可用':'尚未获取'):dataStatus}</dd>
          {!paper && <><dt>科研评价</dt><dd>{evaluationStatus}</dd></>}</dl>
      </details>
      {next && <Link className="investigation-next" to={to(next[0])}>继续查看{next[1]} →</Link>}
    </aside>
    <div className="investigation-content" aria-label={steps[position]?.[1]}>
      {children[selected]}
    </div>
  </div>
}
