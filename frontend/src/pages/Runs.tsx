// 运行事件与文件发布分开查询。阅读模式只生成允许的文本元素，复制和下载始终使用库内正文。
import { useEffect, useRef, useState } from 'react'
import Markdown from 'react-markdown'
import { Link, useParams, useSearchParams } from 'react-router'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { page, run, runDetail, recovered, type Event } from '../api/contract'
import { str } from '../api/decode'
import { request } from '../api/client'
import { useConfig, useRead } from '../api/queries'
import { Badge, Fields, Heading, httpLink, identityName, Pager, Problem, Refresh, Result, time } from '../components/Common'
import { Metrics, Sources } from '../components/Monitoring'

export function Discoveries({ event, onlyNew = false }: { event: Event, onlyNew?: boolean }) {
  const changes = event.changes
  if (!changes) return <p className="notice">该事件未保存变化明细。</p>
  const added = changes.filter(c => c.added)
  // 组号是零基追加位置。只在本事件新增清单与提交计数一致时生成位置链接。
  const total = event.counts?.total
  let position = total != null && total >= added.length && event.counts?.added === added.length ? total - added.length : null
  const rows = onlyNew ? added.slice(0, 5) : changes
  if (!rows.length) return <p className="notice">{onlyNew ? '本轮没有新增身份。' : '本轮没有新增或证据变化。'}</p>
  return <>{rows.map((c, i) => {
    const id = c.added && position != null ? position++ : null
    const first = c.group.rows[0], title = first?.row.titles[0] ?? identityName(c.group.identity)
    return <article className="list-row" key={i}>
      <div className="row-top">
        <Badge good={c.added}>{c.added ? '新增身份' : '证据变化'}</Badge>
        <span className="mono">{first?.row.channel}</span>
      </div>
      <h3>{id == null ? title : <Link to={'/candidates/' + id}>{title}</Link>}</h3>
      <p className="meta">{identityName(c.group.identity)}</p>
      {!onlyNew && !!c.newSources.length && <p>新增来源　{c.newSources.map(identityName).join('、')}</p>}
      {!onlyNew && !!c.updates.length && <p>元数据更新　{c.updates.map(identityName).join('、')}</p>}
      {!onlyNew && c.group.rows.map((r, j) => <p className="meta" key={j}>{r.row.channel} · {r.row.recordId} · 命中 {r.reasons.join('、') || '无'}</p>)}
    </article>
  })}{onlyNew && added.length > rows.length && <p className="notice">本轮共新增 {added.length} 个身份，完整清单见运行详情。</p>}</>
}
export function Runs() {
  const [params, set] = useSearchParams()
  const query = new URLSearchParams({ page: params.get('page') ?? '0', size: '10', sort: 'startedAt-desc' })
  const results = useRead('runs?' + query, page(run))
  return <>
    <Heading title="运行历史"><Refresh roots={['runs']} /></Heading>
    <p className="hint">按实际启动时间从新到旧排列，时间相同按 Run ID 升序。</p>
    <Result query={results}>{p => <section className="panel">
      <div className="section-head">
        <h2>已提交运行</h2>
        <Badge>{p.total} 次</Badge>
      </div>
      {p.items.map(r => <article key={r.runId} className="list-row">
        <div className="row-top">
          <h3>
            <Link to={'/runs/' + r.runId}>{time(r.startedAt)}</Link>
          </h3>
          <Badge good={r.published}>{r.published ? '已确认发布' : '待确认发布'}</Badge>
        </div>
        <p className="mono">Run ID　{r.runId}</p>
        <p className="meta">历史观察
          {time(r.observedAt)}
          <br />平台窗口
          {time(r.windowStart)} 至
          {time(r.windowEnd)}
        </p>
        <Metrics counts={r.counts} />
      </article>)}
      {!p.items.length && <p className="notice">本页尚无已提交运行。</p>}
      <Pager {...p} onPage={n => set({ page: String(n) })} />
    </section>}</Result>
  </>
}
/** 将 Markdown 解释为 React 文本节点。图片只呈现替代文字，链接复用平台 URL 校验。 */
export function BriefReading({ body }: { body: string }) {
  return <article className="reading"><Markdown skipHtml
    urlTransform={url => httpLink(url)}
    components={{
      img: ({ alt }) => <span>{alt}</span>,
      a: ({ href, children }) => href ? <a href={href} target="_blank" rel="noopener noreferrer">{children}</a> : <span>{children}</span>,
      h1: ({ children }) => <h3>{children}</h3>,
      h2: ({ children }) => <h4>{children}</h4>,
      h3: ({ children }) => <h5>{children}</h5>
    }}>{body}</Markdown></article>
}
function Report({ id }: { id: string }) {
  const path = 'runs/' + encodeURIComponent(id)
  const report = useRead(path + '/report', str, true, true), config = useConfig(), client = useQueryClient()
  const [raw, setRaw] = useState(false)
  const [feedback, setFeedback] = useState('')
  const restore = useMutation({
    mutationFn: () => request(path + '/recover-report', recovered, { method: 'POST' }),
    retry: false,
    onSettled: () => client.invalidateQueries({ queryKey: ['runs'] })
  })
  const section = useRef<HTMLElement>(null)
  useEffect(() => {
    if (report.isSuccess && window.location.hash === '#report') section.current?.scrollIntoView()
  }, [id, report.isSuccess])
  async function copy(body: string) {
    try {
      await navigator.clipboard.writeText(body)
      setFeedback('已复制简报')
    } catch {
      setFeedback('复制未获准，可下载原文。')
    }
  }
  function download(body: string) {
    const url = URL.createObjectURL(new Blob([body], { type: 'text/markdown;charset=utf-8' }))
    const a = document.createElement('a')
    a.href = url
    a.download = id + '.md'
    a.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
  return <section id="report" ref={section} className="panel padded">
    <h2>科研简报</h2>
    <Result query={report}>{body => <>
      <div className="actions">
        <button aria-pressed={!raw} onClick={() => setRaw(false)}>阅读模式</button>
        <button aria-pressed={raw} onClick={() => setRaw(true)}>原文模式</button>
        <button onClick={() => void copy(body)}>复制原文</button>
        <button onClick={() => download(body)}>下载 Markdown</button>
        <button disabled={!config.data?.scanEnabled || config.isError || restore.isPending} onClick={() => { if (window.confirm('核验固定报告目录并恢复本次简报？')) restore.mutate() }}>恢复发布</button>
      </div>
      {config.error && <Problem error={config.error} />}
      {config.data && !config.data.scanEnabled && <p className="hint">恢复需以 --radar.web.scan-enabled=true 启动服务。</p>}
      {feedback && <p role="status">{feedback}</p>}
      {restore.error && <Problem error={restore.error} />}
      {restore.isSuccess && <p role="status">文件已核验，数据库已确认发布。</p>}
      {raw ? <pre className="brief">{body}</pre> : <BriefReading body={body} />}
    </>}</Result>
  </section>
}
export function RunDetail() {
  const id = useParams().runId ?? '', query = useRead('runs/' + encodeURIComponent(id), runDetail)
  return <>
    <Heading title="运行详情">
      <Link to="/runs">返回运行历史</Link>
    </Heading>
    <Result query={query}>{r => <>
      <section className="panel padded">
        <div className="row-top">
          <h2>提交记录</h2>
          <Badge good={r.published}>{r.published ? '已确认发布' : '待确认发布'}</Badge>
        </div>
        <p className="mono">{r.runId}</p>
        <Fields rows={[
          ['实际启动', time(r.event.startedAt)],
          ['历史观察', time(r.event.observedAt)],
          ['窗口起点', time(r.event.windowStart)],
          ['窗口终点', time(r.event.windowEnd)]
        ]} />
        <Metrics counts={r.event.counts} />
        <div className="chips">{r.event.keywords?.map(k => <Badge key={k}>{k}</Badge>) ?? '未提供关键词'}</div>
        <p className="hint">发布确认记录数据库曾核验文件的事实。文件当前状态可通过恢复操作核验。</p>
      </section>
      <section className="panel padded">
        <h2>来源采集证据</h2>
        {r.event.sources ? <Sources sources={r.event.sources} /> : <p>未提供</p>}
      </section>
      <section className="panel">
        <div className="section-head">
          <h2>新增与变化成员</h2>
        </div>
        <Discoveries event={r.event} />
      </section>
      <details className="panel padded">
        <summary>查看原始事件 JSON</summary>
        <pre>{JSON.stringify(r.raw, null, 2)}</pre>
      </details>
    </>}</Result>
    <Report key={id} id={id} />
  </>
}
