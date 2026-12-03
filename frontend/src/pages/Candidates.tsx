// 检索词在输入框内短暂停留，稳定后写入地址。数据库负责匹配、排序和分页。
import { useEffect, useRef, useState } from 'react'
import { Link, useSearchParams, useParams } from 'react-router'
import { candidate, detail, page, type SourceEvidence, type Snapshot } from '../api/contract'
import { useRead } from '../api/queries'
import { Badge, External, Fields, Heading, identityName, Pager, Result, time, value } from '../components/Common'

export function Candidates() {
  const [params, setParams] = useSearchParams()
  const q = params.get('q') ?? '', channel = params.get('channel') ?? '', sort = params.get('sort') ?? 'id-asc'
  const [draft, setDraft] = useState(q)
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  useEffect(() => {
    setDraft(q)
    return () => clearTimeout(timer.current)
  }, [params, q])
  function update(changes: Record<string, string>) {
    clearTimeout(timer.current)
    const next = new URLSearchParams(params)
    next.delete('page')
    for (const [key, v] of Object.entries(changes)) { if (v) next.set(key, v); else next.delete(key) }
    setParams(next)
  }
  const query = new URLSearchParams(params)
  query.set('size', '10')
  const results = useRead('candidates?' + query, page(candidate))
  return <>
    <Heading title="资源检索" />
    <div className="toolbar">
      <label className="grow">搜索资源
        <input type="search" placeholder="标题、描述或 DOI" value={draft} onChange={e => {
          const next = e.target.value
          setDraft(next)
          clearTimeout(timer.current)
          timer.current = setTimeout(() => update({ q: next }), 300)
        }} />
      </label>
      <label>发现渠道
        <select value={channel} onChange={e => update({ channel: e.target.value, q: draft })}>
          <option value="">全部渠道</option>
          <option value="ZENODO">Zenodo</option>
          <option value="DATACITE">DataCite</option>
        </select>
      </label>
      <label>排序
        <select value={sort} onChange={e => update({ sort: e.target.value, q: draft })}>
          <option value="id-asc">组号升序</option>
          <option value="firstSeen-desc">首次观察倒序</option>
          <option value="lastSeen-desc">最近观察倒序</option>
        </select>
      </label>
    </div>
    <p className="hint">检索每个来源最后一期引用的标题、描述和 DOI。列表标题代表整个身份组，具体命中可查阅来源证据。</p>
    <Result query={results}>{p => <section className="panel">
      <div className="section-head">
        <h2>候选资源</h2>
        <Badge>{p.total} 个身份</Badge>
      </div>
      {p.items.map(c => <article className="list-row" key={c.id}>
        <div className="row-top">
          <Badge>{c.latestTitleEvidence.channel}</Badge>
          <span className="mono">组 {c.id} · {c.sourceCount} 条来源证据</span>
        </div>
        <h3>
          <Link to={'/candidates/' + c.id}>{c.latestTitle}</Link>
        </h3>
        {c.title !== c.latestTitle && <p>初始标题　{c.title}</p>}
        <div className="meta">自身 DOI　{value(c.doi)}　·　标题依据　{c.latestTitleEvidence.recordId} / 来源 {c.latestTitleEvidence.sourceIndex} / 时期 {c.latestTitleEvidence.periodIndex} / 快照 {c.latestTitleEvidence.snapshotIndex}</div>
        <div className="meta">首次观察　{time(c.firstSeen)}　 ·　 最近观察　{time(c.lastSeen)}</div>
      </article>)}
      {!p.items.length && <p className="notice">当前条件下，本页没有候选资源。</p>}
      <Pager {...p} onPage={n => update({ page: String(n) })} />
    </section>}</Result>
  </>
}

function Metadata({ s }: { s: Snapshot }) {
  return <>
    <h3>{s.titles.join(' / ')}</h3>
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
function Evidence({ source, index }: { source: SourceEvidence, index: number }) {
  const [selected, setSelected] = useState(source.periods.length - 1)
  const period = source.periods[selected]
  return <section className="panel">
    <div className="section-head">
      <h2>{source.channel}</h2>
      <Badge>来源 {index}</Badge>
    </div>
    <div className="padded">
      <p className="meta">平台原始 ID　{source.recordId}</p>
      <label>观察时期
        <select value={selected} onChange={e => setSelected(Number(e.target.value))}>
          {source.periods.map((p, i) => <option key={i} value={i}>时期 {i} · {time(p.lastSeen)}</option>)}</select>
      </label>
      {period && <>
        <p className="hint">{time(period.firstSeen)} 至 {time(period.lastSeen)} · 引用 {period.snapshots.length} 份快照</p>
        {period.snapshots.map(n => <div className="snapshot" key={n}>
          <Badge>快照 {n}</Badge>
          {source.snapshots[n] ? <Metadata s={source.snapshots[n]} /> : <p role="alert">缺少所引用的快照</p>}
        </div>)}
      </>}
    </div>
  </section>
}
export function CandidateDetail() {
  const id = useParams().id ?? ''
  const result = useRead('candidates/' + encodeURIComponent(id), detail)
  return <>
    <Heading title="资源详情">
      <Link to="/candidates">返回资源检索</Link>
    </Heading>
    <Result query={result}>{d => <>
      <div className="identity">
        <Badge>{d.identity.kind === 'doi' ? '自身 DOI' : '来源身份'}</Badge>
        <h2>{identityName(d.identity)}</h2>
        <span>组 {d.id} · {d.sources.length} 条来源证据</span>
      </div>
      {d.sources.map((s, i) => <Evidence key={id + '-' + i} source={s} index={i} />)}
      <section className="panel padded">
        <h2>身份冲突声明</h2>
        {d.conflicts.length ? d.conflicts.map((c, i) => <p key={i}>{identityName(c.local)} → {c.identities.map(identityName).join('、')}</p>) : <p>当前没有相关冲突声明。</p>}
      </section>
    </>}</Result>
  </>
}
