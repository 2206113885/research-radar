// 同源传输边界。GET 接受查询订阅的 AbortSignal，POST 只发送固定头和空正文。
import type { Reader } from './decode'
import { problem } from './contract'
export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) { super(message) }
}
export async function request<T>(path: string, read: Reader<T>, options: {
  signal?: AbortSignal, method?: 'POST', plain?: boolean, status?: number
} = {}): Promise<T> {
  const { plain, method, signal, status = 200 } = options
  const media = plain ? 'text/plain' : 'application/json'
  let response: Response
  try {
    response = await fetch('/api/v1/' + path, {
      method, signal, redirect: 'error',
      headers: method ? { Accept: media, 'X-Radar-Scan': '1' } : { Accept: media }
    })
  } catch (error) {
    if (signal?.aborted) throw error
    throw new ApiError(0, 'NETWORK', method ? '连接中断，请先核对操作结果。' : '无法连接本机服务。')
  }
  const type = response.headers.get('content-type')?.split(';')[0]?.trim()
  if (!response.ok) {
    let message = response.statusText || '请求失败', code = 'HTTP_' + response.status
    if (type === 'application/json') {
      try { ({ message, code } = problem(await response.json())) } catch { /* 无有效业务错误时保留 HTTP 状态。 */ }
    }
    throw new ApiError(response.status, code, message)
  }
  if (response.status !== status || type !== media) throw new Error('服务响应的状态或媒体类型异常')
  return read(plain ? await response.text() : await response.json())
}
