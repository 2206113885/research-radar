// 工作台同时接收旧运行和新版论文投影。用固定响应验证旧事件兼容及原始 PDF 证据的展示方式。
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, expect, it, vi } from 'vitest'
import { Papers } from '../src/pages/Papers'

afterEach(() => { cleanup(); vi.unstubAllGlobals() })

it('显示旧事件的统计且只将已核验的 PDF 地址作为链接', async () => {
  const raw = 'https://example.invalid/sample.pdf'
  const stamp = '2026-12-01T00:00:00Z'
  const paper = {baseId:'2612.01234', version:1, title:'合成论文', summary:'摘要', authors:['作者'],
    primaryCategory:'cs.SE', categories:['cs.SE'], published:stamp, updated:stamp, doi:null, journal:null,
    abstractUrl:'https://arxiv.org/abs/2612.01234v1', pdfUrl:raw}
  const previous = {id:'fixture', startedAt:stamp, windowStart:stamp, outcome:'已提交', reason:'旧运行',
    fresh:1, known:0, changed:0, valid:1, matched:1, requests:[], pages:[], retryLog:'', discoveries:[]}
  vi.stubGlobal('fetch', vi.fn(async (path:string) => Response.json(path.includes('paper-scans')
    ? {scanEnabled:false, active:null, failure:'', runs:[previous]}
    : {total:1, items:[{paper, versions:[1], firstSeen:stamp, lastSeen:stamp, verifiedPdfUrl:null}]})))
  render(<QueryClientProvider client={new QueryClient()}><MemoryRouter><Papers/></MemoryRouter></QueryClientProvider>)
  expect(await screen.findByText('旧运行')).toBeTruthy()
  expect(await screen.findByText(raw)).toBeTruthy()
  expect(screen.getByText('无已核验的版本 PDF 地址')).toBeTruthy()
  expect(document.querySelector('a[href="https://example.invalid/sample.pdf"]')).toBeNull()
  expect(screen.queryByText(/不同版本 0/)).toBeNull()
})
