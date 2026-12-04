// 查看包含不可信卡片的详情，覆盖缺失字段和原始平台入口的目标约束。
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen } from '@testing-library/react'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, expect, it, vi } from 'vitest'
import { ResourceDetail } from '../src/pages/Resources'

afterEach(()=>{cleanup();vi.unstubAllGlobals()})
it('保留未知样本规模、标签引用和卡片原文，只打开与身份相符的平台路径',async()=>{
  const stamp = '2026-12-01T00:00:00Z'
  const fields = {tags:['arxiv:2612.00001'], cardData:{note:'<script>fixture</script>'}}
  vi.stubGlobal('fetch',vi.fn(async()=>Response.json({source:'HF_DATASET',firstSeen:stamp,lastSeen:stamp,hasNext:false,history:[],
    latest:{stableId:'org/repo',path:'org/repo',url:'https://elsewhere.invalid/',created:stamp,modified:stamp,fields}})))
  render(<QueryClientProvider client={new QueryClient()}><MemoryRouter initialEntries={['/resources/1']}>
    <Routes><Route path="/resources/:id" element={<ResourceDetail/>}/></Routes></MemoryRouter></QueryClientProvider>)
  expect(await screen.findByText('arxiv:2612.00001')).toBeTruthy()
  expect(screen.getByText('样本规模').nextElementSibling?.textContent).toBe('未知')
  expect(document.querySelector('a[href="https://elsewhere.invalid/"]')).toBeNull()
  expect(document.querySelector('pre')?.textContent).toContain('<script>fixture</script>')
})

// 平台有时把规模放在标签里，并在各个 configs 内分别声明 features。
it('从规模标签和配置级卡片读回已声明的字段',async()=>{
  const fields={tags:['size_categories:n<1K'],cardData:{configs:[{config_name:'test',features:[{name:'patch',dtype:'string'}]}]}}
  const stamp='2026-12-01T00:00:00Z'
  vi.stubGlobal('fetch',vi.fn(async()=>Response.json({source:'HF_DATASET',firstSeen:stamp,lastSeen:stamp,hasNext:false,history:[],
    latest:{stableId:'org/repo',path:'org/repo',url:'https://huggingface.co/datasets/org/repo',created:stamp,modified:stamp,fields}})))
  render(<QueryClientProvider client={new QueryClient()}><MemoryRouter initialEntries={['/resources/1']}>
    <Routes><Route path="/resources/:id" element={<ResourceDetail/>}/></Routes></MemoryRouter></QueryClientProvider>)
  expect(await screen.findByText('size_categories:n<1K')).toBeTruthy()
  expect(screen.getByText('数据字段').nextElementSibling?.textContent).toContain('patch')
  expect(screen.getByText('数据字段').nextElementSibling?.textContent).toContain('test')
})
