// 小型视图组件统一未知值、失败状态、证据链接与分页的操作方式。
import type { ReactNode } from 'react'
import { useIsFetching, useQueryClient, type UseQueryResult } from '@tanstack/react-query'
import { ApiError } from '../api/client'
import type { Identity } from '../api/contract'
export function Problem({ error }: { error: Error }) {
  return <p role="alert" className="notice error">{error instanceof ApiError && <b>{error.code} · </b>}{error.message}</p>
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
