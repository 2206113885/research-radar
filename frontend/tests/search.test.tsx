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
