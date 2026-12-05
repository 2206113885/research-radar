// 真实 App 的扫描页由配置和登记簿共同控制按钮。用固定 HTTP 响应复现跨窗口竞争。
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, expect, it, vi } from 'vitest'
import App from '../src/App'

afterEach(() => { cleanup(); vi.unstubAllGlobals() })

function openScans(enabled: boolean, disconnect = false) {
  let listReads = 0
  const send = vi.fn(async (url: string, options: RequestInit) => {
    if (url.endsWith('/config')) return Response.json({
      keywords: ['review'], keywordCount: 1, keywordSource: 'LOCAL',
      windowHours: 168, sources: [], requestTimeoutSeconds: 30, sourceTimeoutSeconds: 180,
      extraAttemptsPerSource: 3, maxRetriesPerPage: 1, scanEnabled: enabled, requiredModelVersion: 2
    })
    if (options.method === 'POST' && disconnect) throw new TypeError('连接中断')
    if (options.method === 'POST') return Response.json({ code: 'SCAN_ACTIVE', message: '已有活跃扫描' }, { status: 409 })
    listReads++
    return Response.json({ active: null, finished: [] })
  })
  vi.stubGlobal('fetch', send)
  const client = new QueryClient({defaultOptions: {queries: {retry: false}}})
  render(<QueryClientProvider client={client}><MemoryRouter initialEntries={['/scans']}>
    <App/>
  </MemoryRouter></QueryClientProvider>)
  return { send, reads: () => listReads }
}

it('只读配置下禁用发起扫描并解释启用参数', async () => {
  const { send } = openScans(false)
  await screen.findByText(/--radar.web.scan-enabled=true/)
  const start = screen.getByRole('button', {name:'发起扫描'})
  expect((start as HTMLButtonElement).disabled).toBe(true)
  fireEvent.click(start)
  expect(send.mock.calls.filter(([, options]) => options.method === 'POST')).toHaveLength(0)
})

it('后台竞争返回 409 后刷新列表且不重复提交', async () => {
  const { send, reads } = openScans(true)
  await screen.findByText('本进程尚无扫描任务。')
  const start = screen.getByRole('button', {name:'发起扫描'})
  await waitFor(() => expect((start as HTMLButtonElement).disabled).toBe(false))
  const before = reads()
  fireEvent.click(start)
  expect((await screen.findByRole('alert')).textContent).toContain('已有活跃扫描')
  expect(screen.getByText(/SCAN_ACTIVE/).closest('details')?.open).toBe(false)
  fireEvent.click(screen.getByText('技术诊断'))
  expect(screen.getByText(/SCAN_ACTIVE/).closest('details')?.open).toBe(true)
  expect(reads()).toBeGreaterThan(before)
  expect(send.mock.calls.filter(([, options]) => options.method === 'POST')).toHaveLength(1)
})

// 即使接纳响应未能送达，也只发一次 POST，并给出两种实际可用的核对入口。
it('接纳连接中断后引导核对登记簿和已提交事件', async () => {
  const {send} = openScans(true,true)
  const start = screen.getByRole('button',{name:'发起扫描'})
  await waitFor(() => expect((start as HTMLButtonElement).disabled).toBe(false))
  fireEvent.click(start)
  expect((await screen.findByRole('alert')).textContent).toContain('操作结果待确认')
  expect(screen.getByRole('link',{name:'核对现有任务'}).getAttribute('href')).toBe('/scans')
  expect(screen.getByRole('link',{name:'核对运行记录'}).getAttribute('href')).toBe('/runs')
  expect(send.mock.calls.filter(([,options]) => options.method === 'POST')).toHaveLength(1)
})
