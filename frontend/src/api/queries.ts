// 查询键包含完整资源路径；不同检索条件的在途响应只能更新各自的缓存。
import { useQuery, type QueryClient } from '@tanstack/react-query'
import { ApiError, request } from './client'
import { config, tasks, task } from './contract'
import type { Reader } from './decode'
export function useRead<T>(path: string, read: Reader<T>, enabled = true, plain = false) {
  return useQuery({
    queryKey: [path.split(/[/?]/)[0], path], enabled,
    queryFn: ({ signal }) => request(path, read, { signal, plain })
  })
}
export const useConfig = () => useRead('config', config)
export const activeState = (state: string) => state === 'ACCEPTED' || state === 'RUNNING'
// 周期失败在 30 秒内封顶；同一查询已有 fetch 时 Query 会复用 promise。
const interval = (failures: number, normal: number) => Math.min(30000, normal * 2 ** Math.min(5, failures))
export function useTasks() {
  return useQuery({
    queryKey: ['scans', 'list'],
    queryFn: ({ signal }) => request('scans', tasks, { signal }),
    refetchInterval: q => interval(q.state.fetchFailureCount + (q.state.status === 'error' ? q.state.errorUpdateCount : 0), q.state.data?.active ? 2000 : 10000)
  })
}
export function useTask(id: string | undefined) {
  return useQuery({
    queryKey: ['scans', 'item', id],
    enabled: !!id,
    queryFn: ({ signal }) => request('scans/' + encodeURIComponent(id ?? ''), task, { signal }),
    refetchInterval: q => {
      if (q.state.error instanceof ApiError && q.state.error.status === 404) return false
      if (q.state.data?.endedAt || (q.state.data && !activeState(q.state.data.state))) return false
      return interval(q.state.status === 'error' ? q.state.errorUpdateCount : 0, 2000)
    }
  })
}
export async function refreshHistory(client: QueryClient) {
  await Promise.all(['candidates', 'runs', 'health'].map(key => client.invalidateQueries({ queryKey: [key] })))
}
