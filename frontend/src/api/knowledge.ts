// 本机知识库传输。只有 editKnowledge 向新增的编辑路径发送正文。
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { request } from './client'
import { bool, list, object, shape, str } from './decode'

export const knowledgePage = shape({ enabled: bool, items: list(object), hasNext: bool })
export const knowledgeChildren = shape({ items: list(object), hasNext: bool })
export const cell = (row: Record<string, unknown>, key: string) => typeof row[key] === 'string' ? row[key] as string : ''
export const uuid = (id: string) => /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(id)

/** 私有编辑不自动重试。多个详情入口共享缓存失效。 */
export function useKnowledgeEdit(done?: (id: string) => void) {
  const cache = useQueryClient()
  return useMutation({
    mutationFn: (json: object) => request('knowledge/edit', shape({ id: str }), { method: 'POST', json }),
    retry: false,
    onSuccess: ({id}) => {
      void cache.invalidateQueries({ queryKey: ['knowledge'] })
      done?.(id)
    }
  })
}

/** 计划和标签选择器也分页，每页可独立刷新。 */
export function useKnowledgeList(area: string, params: string, enabled = true) {
  return useQuery({
    queryKey: ['knowledge','list',area,params],
    queryFn: ({signal}) => request('knowledge/'+area+'?'+params,knowledgePage,{signal}),
    enabled, retry:false
  })
}
