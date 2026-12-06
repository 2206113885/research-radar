// 检索词在输入框内短暂停留，稳定后写入地址。数据库负责匹配、排序和分页。
import { Investigation } from '../components/Investigation'
import { KnowledgeActions } from '../components/KnowledgeActions'
import { InvestigationEvaluation } from './Research'
import { RelationPanel } from './Relations'
import { DataAnalysisPanel } from './DataAnalysis'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Link, useLocation, useSearchParams, useParams } from 'react-router'
import { candidate, detail, page, type SourceEvidence, type Snapshot } from '../api/contract'
import { rememberSearchOnExit } from '../searchReload'
import { useRead } from '../api/queries'
import { Badge, External, Fields, Heading, identityName, Pager, Refresh, Result, time, value } from '../components/Common'
import { switchScope } from '../api/investigationScope'

export function Candidates() {
  const [params, setParams] = useSearchParams()
  const q = params.get('q') ?? '', channel = params.get('channel') ?? '', sort = params.get('sort') ?? 'id-asc'
  const [draft, setDraft] = useState(q)
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const location = useLocation()
  const [composing, setComposing] = useState(false)
  // 浏览器导航以目标地址为准。在绘制前清除旧地址的定时器并恢复输入框。
  useLayoutEffect(() => {
    setDraft(q)
    setComposing(false)
    return () => clearTimeout(timer.current)
  }, [location.key, q])

  // 仅在已选字的草稿尚未提交时监听文档退出；站内返回始终遵循目标 URL。
  useEffect(() => {
    if (draft === q || composing) return
    const save = () => rememberSearchOnExit(draft)
    window.addEventListener('pagehide', save)
    return () => window.removeEventListener('pagehide', save)
  }, [draft, q, composing])

  // 词、渠道、排序或容量变化时回首页。旧结果上的翻页仅在查询条件相同时有效。
  function nextParams(changes: Record<string, string>, term: string) {
    const next = new URLSearchParams(params)
    if (term) next.set('q', term)
    else next.delete('q')
    for (const [key, v] of Object.entries(changes)) {
      if (v) next.set(key, v)
      else next.delete(key)
    }
    if (term !== q || !('page' in changes)) next.delete('page')
    return next
  }
  function update(changes: Record<string, string>, term = draft) {
    clearTimeout(timer.current)
    const next = nextParams(changes, term)
    if (next.toString() !== params.toString()) setParams(next)
  }
  function edit(term: string, inComposition: boolean) {
    setDraft(term)
    clearTimeout(timer.current)
    if (!inComposition && term !== q) timer.current = setTimeout(() => update({}, term), 300)
  }
  const size = params.get('size') ?? '10'
  const query = new URLSearchParams(params)
  query.set('size', size)
  // 详情地址携带列表参数，复制、刷新详情或新标签页都能重建返回入口。
  const returnQuery = draft === q || composing ? params : nextParams({}, draft)
  const results = useRead('candidates?' + query, page(candidate))
  return <>
    <Heading title="资源检索"><Refresh roots={['candidates']} /></Heading>
    <div className="toolbar">
      <label className="grow">搜索资源
        <input type="search" placeholder="标题、描述或 DOI" value={draft}
          onCompositionStart={() => { clearTimeout(timer.current); setComposing(true) }}
          onCompositionEnd={e => { setComposing(false); edit(e.currentTarget.value, false) }}
          onChange={e => edit(e.currentTarget.value, composing)} />
      </label>
      <label>发现渠道
        <select disabled={composing} value={channel} onChange={e => update({ channel: e.target.value })}>
          <option value="">全部渠道</option>
          <option value="ZENODO">Zenodo</option>
          <option value="DATACITE">DataCite</option>
        </select>
      </label>
      <label>排序
        <select disabled={composing} value={sort} onChange={e => update({ sort: e.target.value })}>
          <option value="id-asc">组号升序</option>
          <option value="firstSeen-desc">首次观察倒序</option>
          <option value="lastSeen-desc">最近观察倒序</option>
        </select>
      </label>
      <label>每页条数
        <select disabled={composing} value={size} onChange={e => update({ size: e.target.value })}>
          {[10, 20, 50].map(n => <option value={n} key={n}>{n}</option>)}
        </select>
      </label>
    </div>
    <p className="hint">检索每个来源最后一期引用的标题、描述和 DOI。列表标题代表整个身份组，具体命中可查阅来源证据。</p>
    <Result query={results}>{p => <section className="panel">
      <div className="section-head">
        <h2>候选资源</h2>
        <Badge>{p.total} 个身份</Badge>
      </div>
      {p.items.map(c => <article className="resource-row" key={c.id}>
        <div>
          <h3><Link to={{ pathname: '/candidates/' + c.id, search: returnQuery.toString() }}>{c.latestTitle}</Link></h3>
          <div className="resource-links"><span>DOI　{value(c.doi)}</span>
            {c.landingPage && <External url={c.landingPage} label="原始资源" />}
          </div>
          <details className="title-evidence"><summary>标题依据</summary>
            组 {c.id} · {c.latestTitleEvidence.channel} · {c.latestTitleEvidence.recordId} /
            来源 {c.latestTitleEvidence.sourceIndex} / 时期 {c.latestTitleEvidence.periodIndex} / 快照 {c.latestTitleEvidence.snapshotIndex}
            {c.title !== c.latestTitle && <p>初始标题　{c.title}</p>}
          </details>
        </div>
        <div className="resource-facts">
          <div>{c.channels.map(ch => <Badge key={ch}>{ch}</Badge>)} · {c.sourceCount} 条来源</div>
          <div>首次　{time(c.firstSeen)}</div><div>最近　{time(c.lastSeen)}</div>
        </div>
      </article>)}
      {!p.items.length && <p className="notice">当前条件下，本页没有候选资源。</p>}
      <Pager disabled={composing} {...p} onPage={n => update({ page: String(n) })} />
    </section>}</Result>
  </>
}

function Metadata({s,showTitle=true}:{s:Snapshot,showTitle?:boolean}) {
  return <>
    {showTitle?<h3>{s.titles.join(' / ')}</h3>:
      s.titles.length>1&&<p>其他题名 · {s.titles.slice(1).join(' / ')}</p>}
    <div className="description">{s.descriptions.join('\n\n') || '描述未提供'}</div>
    <Fields rows={[
      ['自身 DOI', value(s.doi)],
      ['出版原文', s.publication ? [s.publication.raw, s.publication.precision, s.publication.field].join(' · ') : '未提供'],
      ['平台创建', time(s.created)],
      ['仓储账户', value(s.repository)],
      ['概念 DOI', value(s.conceptDoi)],
      ['版本标签', value(s.version)],
      ['版本索引', value(s.versionIndex)],
      ['平台页面', <External url={s.landingPage} />],
      ['有向版本关系', s.relations.map(r => r.type + ' → ' + r.doi).join('\n') || '未提供']
    ]} />
  </>
}
// 最近一期可以重新引用旧快照。按时期记录中的编号逐份展示，保留多引用和 A→B→A。
function Evidence({ source, index, group }: { source: SourceEvidence, index: number, group: string }) {
  const [selected, setSelected] = useState<number | null>(null)
  const params=new URLSearchParams(useLocation().search)
  const period = source.periods[selected ?? source.periods.length - 1]
  return <section className="panel">
    <div className="section-head">
      <h2>{source.channel}</h2>
      <Badge>来源 {index}</Badge>
    </div>
    <div className="padded">
      <p className="meta">平台原始 ID　{source.recordId}</p>
      <label>观察时期
        <select value={selected ?? 'latest'} onChange={e => setSelected(e.target.value === 'latest' ? null : Number(e.target.value))}>
          <option value="latest">跟随最近一期 · 时期 {source.periods.length - 1}</option>
          {source.periods.map((p, i) => <option key={i} value={i}>时期 {i} · {time(p.lastSeen)}</option>)}</select>
      </label>
      {period && <>
        <p className="hint">{time(period.firstSeen)} 至 {time(period.lastSeen)} · 引用 {period.snapshots.length} 份快照</p>
        {period.snapshots.map(n => <div className="snapshot" key={n}>
          <Badge>快照 {n}</Badge>
          <Link to={switchScope(params,'snapshot',index+':'+n)}>固定此快照</Link>
          <KnowledgeActions kind="SNAPSHOT" identity={group+':'+index+':'+n} label="数据集快照"/>
          {source.snapshots[n] ? <Metadata s={source.snapshots[n]} /> : <p role="alert">缺少所引用的快照</p>}
        </div>)}
      </>}
    </div>
  </section>
}
export function CandidateDetail() {
  const { search } = useLocation()
  const params = new URLSearchParams(search)
  const fixed = params.get('snapshot') ?? ''
  const returnSearch=new URLSearchParams(params.get('q')?{q:params.get('q')!}:{})
  for (const field of ['channel','sort','size','page']) if(params.has(field)) returnSearch.set(field,params.get(field)!)
  const indexes = /^(0|[1-9][0-9]{0,9}):(0|[1-9][0-9]{0,9})$/.exec(fixed)
  const id = useParams().id ?? ''
  const result = useRead('candidates/' + encodeURIComponent(id), detail)
  return <>
    <Result query={result}>{d => {
      const chosen=indexes?d.sources[Number(indexes[1])]?.snapshots[Number(indexes[2])]:undefined
      if(fixed&&!chosen) return <p role="alert">所选快照不存在。 <Link to={switchScope(params,'snapshot','')}>查看最近记录</Link></p>
      return <>
      <Heading title={chosen?.titles[0]??identityName(d.identity)??'数据集'}>
        <Link to={{pathname:'/candidates',search:returnSearch.toString()}}>返回资源检索</Link>
      </Heading>
      <p className="investigation-identity">{identityName(d.identity)} · {fixed?'固定快照 '+fixed:d.sources.length+' 条来源证据'}
        {fixed&&<> · <Link to={switchScope(params,'snapshot','')}>返回最近快照</Link></>}</p>
      <Investigation kind="candidate" id={id}>{{
      overview:<>{chosen && <section className="panel"><h2>固定快照元数据</h2>
        <KnowledgeActions kind="SNAPSHOT" identity={id+':'+fixed} label="数据集快照"/>
        <Metadata s={chosen} showTitle={false}/>
      </section>}
      {chosen?<details><summary>查看该数据集的其他历史快照</summary>
        {d.sources.map((s,i)=><Evidence key={i} source={s} index={i} group={id}/>)}</details>
        :d.sources.map((s,i)=><Evidence key={i} source={s} index={i} group={id}/>)}
      <section className="panel padded">
        <h2>身份冲突声明</h2>
        {d.conflicts.length ? d.conflicts.map((c, i) => <p key={i}>{identityName(c.local)} → {c.identities.map(identityName).join('、')}</p>) : <p>当前没有相关冲突声明。</p>}
      </section></>,
      studies:<RelationPanel key={id} kind="candidate" id={id}/>,
      data:<DataAnalysisPanel key={'data-' + id} kind="candidate" id={id}/>,
      value:<InvestigationEvaluation key={id} kind="candidate" id={id}/>,
      plan:<section className="panel step-card"><h2>研究计划</h2>
        <KnowledgeActions kind="CANDIDATE" identity={id} label="数据集"/>
        <Link to="/my-research?tab=projects">打开研究项目</Link>
      </section>
      }}</Investigation>
    </>}}</Result>
  </>
}
