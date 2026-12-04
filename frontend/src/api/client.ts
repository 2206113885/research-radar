// 同源传输边界。一次等待预算覆盖连接和正文。查询订阅的取消信号优先保留原原因。
import type { Reader } from './decode'
import { problem } from './contract'
export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) { super(message) }
}

/** GET 和显式 POST 共用完整响应的 30 秒时限，释放定时器后才向页面交付解码结果。 */
export async function request<T>(path: string, read: Reader<T>, options: {
  signal?: AbortSignal, method?: 'POST', plain?: boolean, status?: number, json?: object
} = {}): Promise<T> {
  const { plain, method, signal, status = 200, json } = options
  const media = plain ? 'text/plain' : 'application/json'
  const deadline = new AbortController()
  const timer = setTimeout(() => deadline.abort(), 30000)
  const combined = signal ? AbortSignal.any([signal, deadline.signal]) : deadline.signal
  try {
    const response = await fetch('/api/v1/' + path, {
      method, signal: combined, redirect: 'error', body: json ? JSON.stringify(json) : undefined,
      headers: method ? { Accept: media, 'X-Radar-Scan': '1', ...(json ? { 'Content-Type': 'application/json' } : {}) } : { Accept: media }
    })
    const type = response.headers.get('content-type')?.split(';')[0]?.trim()
    if (!response.ok) {
      let message = response.statusText || '请求失败', code = 'HTTP_' + response.status
      if (type === 'application/json') {
        const body = await response.text()
        try { ({ message, code } = problem(JSON.parse(body))) } catch { /* 格式异常时保留 HTTP 状态。 */ }
      }
      throw new ApiError(response.status, code, message)
    }
    if (response.status !== status || type !== media) throw new Error('服务响应的状态或媒体类型异常')
    return read(plain ? await response.text() : await response.json())
  } catch (error) {
    if (signal?.aborted) throw signal.reason
    const timeout = deadline.signal.aborted
    if (!timeout && !(error instanceof TypeError)) throw error
    const cause = timeout ? '等待服务响应超时。' : '连接中断。'
    const action = method ? '操作结果待确认，请先核对现有任务及运行记录。' : '可以重新读取。'
    throw new ApiError(0, timeout ? 'TIMEOUT' : 'NETWORK', cause + action)
  } finally {
    clearTimeout(timer)
  }
}
