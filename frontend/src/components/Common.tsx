// 小型视图组件统一未知值、失败状态、证据链接与分页的操作方式。
import type { ReactNode } from 'react'
import type { UseQueryResult } from '@tanstack/react-query'
import { ApiError } from '../api/client'
import type { Identity } from '../api/contract'
export function Problem({ error }: { error: Error }) {
  return <p role="alert" className="notice error">{error instanceof ApiError && <b>{error.code} · </b>}{error.message}</p>
}
export function Result<T>({ query, children }: { query: UseQueryResult<T, Error>, children: (data: T) => ReactNode }) {
  if (query.isError) return <div>
    <Problem error={query.error} />
    <button onClick={() => void query.refetch()}>重新读取</button>
  </div>
  if (!query.isSuccess) return <p role="status" className="notice">正在读取…</p>
  return children(query.data)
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
export function External({ url }: { url: string | null }) {
  if (!url) return <>未提供</>
  try {
    const parsed = new URL(url)
    if (['http:', 'https:'].includes(parsed.protocol) && !parsed.username && !parsed.password)
      return <a href={parsed.href} target="_blank" rel="noopener noreferrer">{url} ↗</a>
  } catch { /* 无效地址仍作为证据文本显示。 */ }
  return <span>{url}（不可打开）</span>
}
export function Pager({ page, size, total, onPage }: { page: number, size: number, total: number, onPage: (n: number) => void }) {
  return <div className="pager">
    <span>共 {total} 条 · 第 {page + 1} 页</span>
    <button disabled={page <= 0} onClick={() => onPage(page - 1)}>上一页</button>
    <button disabled={(page + 1) * size >= total} onClick={() => onPage(page + 1)}>下一页</button>
  </div>
}
export function Fields({ rows }: { rows: [string, ReactNode][] }) {
  return <dl className="fields">{rows.map(([label, content]) => <div key={label}>
    <dt>{label}</dt>
    <dd>{content}</dd>
  </div>)}</dl>
}
