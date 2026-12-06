// 指定版本页面从 URL 恢复身份和页码。全文证据与本机写入分开请求，查阅和刷新只发送 GET。
import { Investigation } from '../components/Investigation'
import { KnowledgeActions } from '../components/KnowledgeActions'
import { trackTask } from '../components/WorkTasks'
import { RelationPanel } from './Relations'
import { Link, useLocation, useParams, useSearchParams } from 'react-router'
import { useQuery, useMutation } from '@tanstack/react-query'
import { request } from '../api/client'
import { shape, str, num, list, bool, nullable } from '../api/decode'
import { useRead } from '../api/queries'
import { External, Fields, Heading, Operation, Problem, Result, time } from '../components/Common'

/** 只接收服务端已解码的当前版本字段，空证据代表尚未成功登记。 */
import { PaperAnalysisPanel } from './PaperAnalysisPanel'
const task = shape({stage:str,active:bool,elapsedMillis:nullable(num)})
const evidence = shape({state:str,downloadState:str,url:str,fetchedAt:nullable(str),sha256:nullable(str),bytes:num,parser:nullable(str),
  parsedAt:nullable(str),pages:nullable(num),extracted:num,blank:num,characters:num,license:str})
const view = shape({enabled:bool, task:nullable(task), detail:shape({supported:bool,integrity:str,
  verifiedPdfUrl:nullable(str), evidence:nullable(evidence), paper:shape({baseId:str,version:num,title:str,
    summary:str,authors:list(str),abstractUrl:str,pdfUrl:nullable(str)})})})
const pageText = shape({page:num,text:str,characters:num,blank:bool,sha256:str})

/** 仅轮询当前任务。用户选页时使用带页码的独立缓存键，避免展示其它页的结果。 */
export function PaperDetail() {
  const {id,version} = useParams()
  const location=useLocation()
  const path = 'paper-versions/' + encodeURIComponent(id ?? '') + '/' + encodeURIComponent(version ?? '')
  const [params,setParams] = useSearchParams()
  function selectPage(n: number | string) {
    setParams(previous => {
      const next = new URLSearchParams(previous)
      next.set('page', String(n))
      next.set('step','fulltext')
      return next
    }, {preventScrollReset:true})
  }
  const current = Number(params.get('page') ?? 1)
  const detail = useQuery({queryKey:[path], queryFn:({signal}) => request(path,view,{signal}),
    refetchInterval:q => q.state.data?.task?.active ? 900 : false})
  const fetchPdf = useMutation({mutationFn:() => request(path,task,{method:'POST',status:202}),retry:false,
    onSuccess:()=>trackTask({id:path,kind:'pdf',action:'全文获取与解析',target:(id??'')+'v'+version,
      href:location.pathname+'?step=fulltext',record:path}),
    onSettled:() => detail.refetch()})
  const e = detail.data?.detail.evidence
  const currentStep=params.get('step')
  const readable = detail.isSuccess && !!e && !detail.data?.detail.integrity && Number.isSafeInteger(current) && current >= 1 && current <= e.extracted
    && (currentStep==='fulltext'||!currentStep&&params.has('page'))
  const page = useRead(path + '/pages/' + current,pageText,readable)
  return <>
    <Link to={'/papers?' + new URLSearchParams({q:(id ?? '').replace('~','/')})}>返回该论文的版本列表</Link>
    <Result query={detail}>{({detail:d,task:t,enabled}) => <>
      <Heading title={d.paper.title}/>
      <p>arXiv:{d.paper.baseId}v{d.paper.version} · {d.paper.authors.join('、')}</p>
      <Investigation kind="paper" id={id ?? ''} version={d.paper.version} fullText={!!e?.extracted && !d.integrity}>{{
      overview:<section className="panel resource-intro"><h2>摘要</h2><p className="paper-summary">{d.paper.summary}</p>
        <External url={d.paper.abstractUrl} label="arXiv 摘要页"/> {d.verifiedPdfUrl && <External url={d.verifiedPdfUrl} label="核对该版本官方 PDF"/>}
      </section>,
      studies:<RelationPanel key={path} kind="paper" id={id ?? ''} version={d.paper.version} title={d.paper.title}/>,
      fulltext:<><section className="panel"><h2>全文证据</h2>
        <Operation action="全文获取与解析" target={d.paper.baseId+'v'+d.paper.version}
          active={!!t?.active} elapsed={t?.elapsedMillis}
          stage={d.integrity ? '缓存完整性异常 · ' + d.integrity : t?.stage || e?.state || '尚未获取'}/>
        {!d.supported && <p>全文需要显式升级至关系模型 4。</p>}
        {!d.verifiedPdfUrl && <p>该版本缺少可信 PDF 地址。</p>}
        {!enabled && <p>本机写入开关已关闭。</p>}
        {!!t?.active && <p className="hint">全文任务执行中，可继续阅读已入库的摘要。</p>}
        <button disabled={!enabled || !d.supported || !d.verifiedPdfUrl || !!d.integrity || t?.active || fetchPdf.isPending}
          onClick={()=>fetchPdf.mutate()}>{e?.sha256 ? '核验缓存' : '获取全文'}</button>
        {fetchPdf.isError && <Problem error={fetchPdf.error}/>}
        <details><summary>全文来源与技术详情</summary>
        <Fields rows={[[ '平台 PDF 链接原文', d.paper.pdfUrl ?? '未提供' ]]}/>
        {e && <Fields rows={[[ '实际请求地址',e.url ],['获取时间',e.fetchedAt ? time(e.fetchedAt) : '未完成'],
          ['下载状态',e.downloadState],['文件字节数',String(e.bytes)],['SHA-256',e.sha256 ?? '未登记'],['解析器',e.parser ?? '未完成'],
          ['解析时间',e.parsedAt ? time(e.parsedAt) : '未完成'],['物理页 / 提取页 / 空白页',(e.pages ?? '未知')+' / '+e.extracted+' / '+e.blank],
          ['提取字符',String(e.characters)],['许可证',e.license]]}/>}</details>
      </section>
      {!!e?.extracted && !d.integrity && <section id="page-evidence" className="paper-reader"><div className="section-head"><h2>逐页正文</h2>
        {params.has('analysis') && <Link to={'?'+new URLSearchParams({...Object.fromEntries(params),step:'analysis'})}>返回分析报告</Link>}</div>
        <p>保留 PDF 文本流顺序。双栏、公式和图表可打开官方 PDF 对照。</p>
        <label>物理页码 <select value={current} onChange={ev=>selectPage(ev.target.value)}>
          {Array.from({length:e.extracted},(_,i)=><option key={i} value={i+1}>{i+1}</option>)}</select></label>
        {readable && <Result query={page}>{p=>page.isError ? null : p.sha256 !== e.sha256 || p.page !== current
          ? <p role="alert">本页与当前文件证据不一致。</p> : <><p>第 {p.page} 页 · {p.characters} 字符</p>
          {p.blank ? <p>本页无可提取文字</p> : <pre className="page-text">{p.text}</pre>}</>}</Result>}
      </section>}</>,
      analysis:<PaperAnalysisPanel key={path} path={path} base={d.paper.baseId} version={d.paper.version}
        pages={d.integrity ? 0 : e?.extracted ?? 0} pdf={d.integrity?null:e?.sha256??null} onPage={selectPage}/>,
      plan:<section className="panel step-card"><h2>研究计划</h2>
        <KnowledgeActions kind="PAPER" identity={d.paper.baseId} label="论文基础身份"/>
        <KnowledgeActions kind="PAPER_VERSION" identity={d.paper.baseId+':'+d.paper.version} label={'论文 v'+d.paper.version}/>
        <Link to="/my-research?tab=projects">打开研究项目</Link>
      </section>
      }}</Investigation>
    </>}</Result>
  </>
}
