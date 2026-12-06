// 小型视图组件统一未知值、失败状态、证据链接与分页的操作方式。
import type { ReactNode } from 'react'
import { useIsFetching, useQueryClient, type UseQueryResult } from '@tanstack/react-query'
import { ApiError } from '../api/client'
import type { Identity } from '../api/contract'
export function Problem({ error }: { error: Error }) {
  const code = error instanceof ApiError ? error.code : ''
  const help = code === 'DATABASE_UNAVAILABLE' ? '确认本机 PostgreSQL 已启动，再重新读取。'
    : code.endsWith('SCHEMA_NOT_READY') ? '请核对当前所连接的数据库和关系模型。'
    : code === 'WRITE_FORBIDDEN' ? '确认工作台启用了本机写入，并从当前页面重新操作。'
    : code === 'NOT_FOUND' ? '从所属资源的历史中核对记录、版本和编号。'
    : code === 'PLAN_ERROR' ? '在设置中核对当前模型、连接和接收方。'
    : code.endsWith('_ACTIVE') || code === 'ACTIVE' ? '等待当前任务完成后再提交。'
    : undefined
  return <div className="notice error">
    <p role="alert">{error.message}</p>
    {help && <p>{help}</p>}
    {error instanceof ApiError && <details><summary>技术诊断</summary>
      <code>{error.code} · HTTP {error.status}</code>
    </details>}
  </div>
}

/** 后台动作共享阶段反馈。只有已知时长才显示耗时，诊断编号留在展开区。 */
export function Operation({ action, target, stage, active = false, elapsed, id, children }: {
  action: string, target?: string, stage: string, active?: boolean, elapsed?: number | null,
  id?: string, children?: ReactNode
}) {
  return <section className={'operation' + (active ? ' operation-active' : '')} aria-label={action}>
    <div role="status" className="operation-summary"><strong>{action}</strong>
      <span>{stage}{elapsed != null && ' · ' + (elapsed / 1000).toFixed(1) + ' 秒'}</span>
    </div>
    {target && <p>{target}</p>}
    {children}
    {id && <details><summary>任务编号</summary><code>{id}</code></details>}
  </section>
}
export function Result<T>({ query, children }: { query: UseQueryResult<T, Error>, children: (data: T) => ReactNode }) {
  return <>
    {query.isError && <div><Problem error={query.error} />
      <button onClick={() => void query.refetch()}>重新读取</button>
    </div>}
    {query.data !== undefined ? children(query.data) : query.isPending && <p role="status" className="notice">
      {query.fetchStatus === 'idle' ? '尚未读取' : '正在读取…'}
    </p>}
  </>
}
// 所有活跃读订阅重新取数，包括总览的多个独立端点；已卸载的页面下次再读。
export function Refresh({ roots }: { roots: string[] }) {
  const client = useQueryClient()
  const filter = { predicate: (query: {queryKey: readonly unknown[]}) => roots.includes(String(query.queryKey[0])) }
  const busy = useIsFetching(filter) > 0
  return <div className="actions">
    <button aria-busy={busy} onClick={() => void client.invalidateQueries(filter)}>刷新数据</button>
    {busy && <button onClick={() => void client.cancelQueries({...filter, type:'active'})}>取消读取</button>}
  </div>
}
export function Heading({ title, children }: { title: string, children?: ReactNode }) {
  return <header className="page-head">
    <h1>{title}</h1>
    {children}
  </header>
}
export function Badge({ children, good = false }: { children: ReactNode, good?: boolean }) {
  return <span className={'badge' + (good ? ' good' : '')}>{children}</span>
}
export const value = (v: string | number | null | undefined) => v == null || v === '' ? '未提供' : v
export const time = (v: string | null | undefined) => v ? v.replace('T', ' ').replace(/Z$/, ' UTC') : '未提供'
/** 在普通阅读视图缩写指纹。详情与导出继续使用完整原值。 */
export const shortFingerprint = (value:string) => value.replace(/\b(?:[a-f0-9]{64}|[a-f0-9]{40})\b/gi, hash=>hash.slice(0,8)+'…')
export const identityName = (i: Identity) => i.kind === 'doi' ? i.name : [i.channel, i.id].filter(Boolean).join(' / ')
// 平台证据和简报共用同一绝对地址策略，拒绝隐式基址及带凭据的链接。
export function httpLink(url: string) {
  try {
    const parsed = new URL(url)
    if (['http:', 'https:'].includes(parsed.protocol) && !parsed.username && !parsed.password)
      return parsed.href
  } catch { /* 无效地址仍作为证据文本显示。 */ }
  return undefined
}
export function External({ url, label }: { url: string | null, label?: string }) {
  if (!url) return <>未提供</>
  const href = httpLink(url)
  if (href) return <a href={href} target="_blank" rel="noopener noreferrer">{label ?? url} ↗</a>
  return <span>{url}（不可打开）</span>
}
export function Pager({ page, size, total, onPage, disabled = false }: { page: number, size: number, total: number, disabled?: boolean, onPage: (n: number) => void }) {
  return <div className="pager">
    <span>共 {total} 条 · 第 {page + 1} 页</span>
    <button disabled={disabled || page <= 0} onClick={() => onPage(page - 1)}>上一页</button>
    <button disabled={disabled || (page + 1) * size >= total} onClick={() => onPage(page + 1)}>下一页</button>
  </div>
}
export function Fields({ rows }: { rows: [string, ReactNode][] }) {
  return <dl className="fields">{rows.map(([label, content]) => <div key={label}>
    <dt>{label}</dt>
    <dd>{content}</dd>
  </div>)}</dl>
}
