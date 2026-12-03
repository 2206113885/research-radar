// HTTP 边界测试使用内存 Response；检查非 JSON 错误、取消、空正文与未知值策略。
import { afterEach, describe, expect, it, vi } from 'vitest'
import { request } from '../src/api/client'
import { accepted, run, task } from '../src/api/contract'
import { str } from '../src/api/decode'
afterEach(() => vi.unstubAllGlobals())
function respond(body: string, status: number, type: string) {
  const fetcher = vi.fn().mockResolvedValue(new Response(body, { status, headers: { 'Content-Type': type } }))
  vi.stubGlobal('fetch', fetcher)
  return fetcher
}
describe('同源请求契约', () => {
  it('接纳写请求无查询串和正文，仅发送一次', async () => {
    const f = respond('{"runId":"r","state":"ACCEPTED","statusPath":"/api/v1/scans/r"}', 202, 'application/json')
    expect((await request('scans', accepted, { method: 'POST', status: 202 })).state).toBe('ACCEPTED')
    expect(f.mock.calls).toHaveLength(1)
    expect(f.mock.calls[0]?.[0]).toBe('/api/v1/scans')
    expect(f.mock.calls[0]?.[1].body).toBeUndefined()
    expect(f.mock.calls[0]?.[1].headers['X-Radar-Scan']).toBe('1')
  })
  it.each([400, 403, 404, 409, 500, 503])('保留 HTTP %s 的业务代码', async status => {
    respond('{"code":"PROBLEM","message":"固定原因"}', status, 'application/json')
    await expect(request('config', str)).rejects.toMatchObject({ code: 'PROBLEM', status, message: '固定原因' })
  })
  it('异常错误页仍保留 HTTP 诊断', async () => {
    respond('<html>error</html>', 503, 'text/html')
    await expect(request('health', str)).rejects.toMatchObject({ code: 'HTTP_503' })
  })
  it('媒体类型错误时拒绝解释', async () => {
    respond('{}', 200, 'text/html')
    await expect(request('runs', str)).rejects.toThrow('媒体类型')
  })
  it('原文保留空格及 CRLF', async () => {
    const raw = '标题\r\n\n  '
    respond(raw, 200, 'text/plain;charset=UTF-8')
    expect(await request('runs/r/report', str, { plain: true })).toBe(raw)
  })
  it('取消时保留 AbortError', async () => {
    const c = new AbortController()
    c.abort()
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(c.signal.reason))
    await expect(request('scans', str, { signal: c.signal })).rejects.toMatchObject({ name: 'AbortError' })
  })
  it('写入遇到网络失败时提示先核对', async () => {
    const f = vi.fn().mockRejectedValue(new TypeError())
    vi.stubGlobal('fetch', f)
    await expect(request('scans', accepted, { method: 'POST' })).rejects.toThrow('先核对')
    expect(f).toHaveBeenCalledTimes(1)
  })
  it('旧事件的未提供计数与时间保持未知', () => { expect(run({ runId: 'r', published: false }).counts).toBeNull() })
  it('关键字段不符合契约时停止展示', () => { expect(() => task({ runId: 123 })).toThrow('文本') })
})

// 响应头已到但正文挂起。模拟 Fetch 在对应 signal 中止时终止正文读取。
it.each(['超时','取消'])('正文阶段%s释放订阅，并保留不同诊断', async reason => {
  vi.useFakeTimers()
  try {
    const caller = new AbortController()
    const send = vi.fn(async (_url: string, options: RequestInit) => ({
      ok:true, status:202, headers:new Headers({'Content-Type':'application/json'}),
      json: () => new Promise((_resolve, reject) => {
        options.signal!.addEventListener('abort', () => reject(options.signal!.reason), {once:true})
      })
    }))
    vi.stubGlobal('fetch',send)
    const response = request('scans',accepted,{signal:caller.signal,method:'POST',status:202})
    const check = expect(response).rejects.toMatchObject(reason === '取消' ? {name:'AbortError'} :
      {code:'TIMEOUT', message:expect.stringContaining('先核对现有任务及运行记录')})
    await Promise.resolve()
    if (reason === '取消') caller.abort()
    await vi.advanceTimersByTimeAsync(30000)
    await check
    expect(send).toHaveBeenCalledTimes(1)
  } finally { vi.useRealTimers() }
})
