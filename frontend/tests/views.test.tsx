// 可访问名称和页面文本是测试接口。验证按钮、零值、未知结果、外部链接与恢复反馈。
import { afterEach, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { MemoryRouter, Routes, Route } from 'react-router'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { TaskView, Metrics } from '../src/components/Monitoring'
import { External, Pager, time } from '../src/components/Common'
import { RunDetail } from '../src/pages/Runs'
import type { Task } from '../src/api/contract'
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})
const task: Task = {
  runId: 'test',
  state: 'RUNNING',
  stage: 'STORAGE',
  startedAt: '2026-01-01T00:00:00Z',
  endedAt: null,
  counts: null,
  sources: {},
  historyStatus: '提交中',
  reportStatus: '未发布',
  logStatus: '未发布'
}
it.each([['PARTIAL', '科研历史已提交'], ['COMMIT_UNKNOWN', '提交结果待确认'], ['FAILED', '失败'], ['CUSTOM', '未知状态']])('展示终态 %s', (state, expected) => {
  render(<MemoryRouter>
    <TaskView t={{ ...task, state: state! }} />
  </MemoryRouter>)
  expect(screen.getByText(new RegExp(expected!))).toBeTruthy()
})
it('记录完整 UTC 纳秒', () => expect(time('2026-12-02T00:00:00.000000001Z')).toBe('2026-12-02 00:00:00.000000001 UTC'))
it('把实际零与缺值分别显示', () => {
  render(<Metrics counts={{ added: 0, duplicates: null, changed: null, trackedConfirmed: null, trackedChanged: null, total: 0 }} />)
  expect(screen.getByText('0')).toBeTruthy()
  expect(screen.getAllByText('未提供')).toHaveLength(4)
})
it.each(['javascript:void(0)', 'data:text/plain,test', 'broken', 'https://user@example.org/'])('不激活异常地址 %s', url => {
  render(<External url={url} />)
  expect(screen.queryByRole('link')).toBeNull()
})
it('外部页面独立打开', () => {
  render(<External url="https://example.org/a" />)
  expect(screen.getByRole('link').getAttribute('rel')).toContain('noopener')
})
it('分页按钮按数据库总数计算', () => {
  const onPage = vi.fn()
  render(<Pager size={10} page={1} total={12} onPage={onPage} />)
  expect((screen.getByText('下一页') as HTMLButtonElement).disabled).toBe(true)
  fireEvent.click(screen.getByText('上一页'))
  expect(onPage).toHaveBeenCalledWith(0)
})
// 错误类别和提示取自恢复 API，未发布的报告也可阅读；浏览器永远不解释报告里的标签。
it.each([
  ['REPORT_CONFLICT', 409, '同名文件冲突'],
  ['REPORT_FILE_FAILED', 500, '文件发布失败'],
  ['PUBLICATION_UNCONFIRMED', 503, '已核验，数据库待确认']
] as const)('恢复反馈 %s', async (code, status, message) => {
  const report = '<script>untrusted text</script>\n'
  vi.stubGlobal('confirm', () => true)
  vi.stubGlobal('fetch', vi.fn(async (path: string) => {
    if (path.endsWith('/report')) return new Response(report, { headers: { 'Content-Type': 'text/plain' } })
    if (path.endsWith('/recover-report')) return Response.json({ code, message }, { status })
    if (path.endsWith('/config')) return Response.json({
      keywords: [],
      keywordCount: 0,
      keywordSource: 'LOCAL',
      windowHours: 168,
      sources: [],
      requestTimeoutSeconds: 30,
      sourceTimeoutSeconds: 180,
      extraAttemptsPerSource: 3,
      maxRetriesPerPage: 1,
      scanEnabled: true,
      requiredModelVersion: 2
    })
    return Response.json({ runId: 'fixture', published: false, event: {} })
  }))
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const { container } = render(<QueryClientProvider client={client}>
    <MemoryRouter initialEntries={['/runs/fixture']}>
      <Routes>
        <Route path="/runs/:runId" element={<RunDetail />} />
      </Routes>
    </MemoryRouter>
  </QueryClientProvider>)
  await screen.findByText(report.trim())
  expect(container.querySelector('.brief')?.textContent).toBe(report)
  expect(container.querySelector('.brief script')).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '恢复发布' }))
  expect((await screen.findByRole('alert')).textContent).toContain(code)
  expect(screen.getByRole('alert').textContent).toContain(message)
})
