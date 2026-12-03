// 用户从已分享的第 3 页开始输入新词。故意让旧请求最后返回，检验取消与查询键隔离。
import {QueryClient, QueryClientProvider} from '@tanstack/react-query'
import {act, cleanup, fireEvent, render, screen, waitFor} from '@testing-library/react'
import {MemoryRouter} from 'react-router'
import {afterEach, expect, it, vi} from 'vitest'
import {Candidates} from '../src/pages/Candidates'
afterEach(() => {cleanup(); vi.unstubAllGlobals()})
it('防抖输入保留渠道与排序，重置页号，取消慢响应', async () => {
  const paths:URL[] = []
  let signal:AbortSignal|undefined
  let release!: (response:Response) => void
  vi.stubGlobal('fetch', vi.fn(async (url:string, options:RequestInit) => {
    const api = new URL(url,'http://127.0.0.1')
    paths.push(api)
    if (!api.searchParams.has('q')) {
      signal = options.signal ?? undefined
      return new Promise<Response>(resolve => {release = resolve})
    }
    return Response.json({page:0,size:10,total:7,items:[]})
  }))
  const client = new QueryClient({defaultOptions:{queries:{retry:false}}})
  render(<QueryClientProvider client={client}><MemoryRouter initialEntries={['/candidates?page=2&channel=ZENODO&sort=firstSeen-desc']}>
    <Candidates/></MemoryRouter></QueryClientProvider>)
  await waitFor(() => expect(paths).toHaveLength(1))
  const search = screen.getByRole('searchbox')
  fireEvent.change(search,{target:{value:'复'}})
  fireEvent.change(search,{target:{value:'复现 + DOI'}})
  await screen.findByText('7 个身份')
  expect(paths).toHaveLength(2)
  expect(Object.fromEntries(paths[1]!.searchParams)).toEqual({q:'复现 + DOI',channel:'ZENODO',sort:'firstSeen-desc',size:'10'})
  expect(signal?.aborted).toBe(true)
  await act(async () => release(Response.json({page:2,size:10,total:99,items:[]})))
  expect(screen.queryByText('99 个身份')).toBeNull()
  expect(screen.getByText('7 个身份')).toBeTruthy()
})

// 记录每一次实际发出的查询，确保一次用户操作只触发一组完整条件。
function openList() {
  const urls: URL[] = []
  vi.stubGlobal('fetch', vi.fn(async (path: string) => {
    const url = new URL(path, 'http://127.0.0.1')
    urls.push(url)
    return Response.json({page:Number(url.searchParams.get('page')), size:10, total:39 + urls.length, items:[]})
  }))
  render(<QueryClientProvider client={new QueryClient()}><MemoryRouter initialEntries={['/candidates?page=1']}>
    <Candidates/></MemoryRouter></QueryClientProvider>)
  return urls
}
it.each(['下一页','发现渠道','排序','每页条数'])('防抖期间操作%s，合并词并回到首页', async label => {
  const urls = openList()
  await screen.findByText('40 个身份')
  fireEvent.change(screen.getByRole('searchbox'), {target:{value:'仓库'}})
  const change: Record<string, [string,string]> = {发现渠道:['channel','DATACITE'],排序:['sort','lastSeen-desc'],每页条数:['size','50']}
  const choice = change[label]
  if (choice) fireEvent.change(screen.getByLabelText(label), {target:{value:choice[1]}})
  else fireEvent.click(screen.getByText(label))
  await waitFor(() => expect(urls).toHaveLength(2))
  const latest = urls[1]!.searchParams
  expect(latest.get('q')).toBe('仓库')
  expect(latest.has('page')).toBe(false)
  if (choice) expect(latest.get(choice[0])).toBe(choice[1])
})
it('拼音停留超过防抖时限也不查询，选字结束后才提交', async () => {
  const urls = openList()
  await screen.findByText('40 个身份')
  const input = screen.getByRole('searchbox')
  fireEvent.compositionStart(input)
  fireEvent.change(input,{target:{value:'yan'}})
  await new Promise(resolve => setTimeout(resolve,350))
  expect(urls).toHaveLength(1)
  fireEvent.change(input,{target:{value:'研究'}})
  fireEvent.compositionEnd(input)
  await waitFor(() => expect(urls[1]?.searchParams.get('q')).toBe('研究'))
})
it('手动刷新重新读取当前数据库页', async () => {
  const urls = openList()
  await screen.findByText('40 个身份')
  fireEvent.click(screen.getByRole('button',{name:'刷新数据'}))
  await screen.findByText('41 个身份')
  await waitFor(() => expect(urls.map(u => u.href)).toEqual([urls[0]!.href,urls[0]!.href]))
})

// 通过真实按钮取消首个等待中的 GET，再按刷新读取已变化的数据库页。
it('用户取消当前 GET 后仍可手动重新读取', async () => {
  let signal:AbortSignal | undefined
  vi.stubGlobal('fetch',vi.fn(async (_path:string, options:RequestInit) => {
    if (signal) return Response.json({page:0,size:10,total:4,items:[]})
    signal = options.signal!
    return new Promise<Response>((_resolve,reject) => options.signal!.addEventListener('abort',() => reject(options.signal!.reason)))
  }))
  render(<QueryClientProvider client={new QueryClient()}><MemoryRouter><Candidates/></MemoryRouter></QueryClientProvider>)
  fireEvent.click(await screen.findByRole('button',{name:'取消读取'}))
  expect(signal?.aborted).toBe(true)
  fireEvent.click(screen.getByRole('button',{name:'刷新数据'}))
  await screen.findByText('4 个身份')
})
