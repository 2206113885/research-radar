// 防抖期间整页重载会销毁 React 树。仅在当前标签页暂存离开时已选定的词，启动即消费。
const key = 'radar.pendingSearch'

/** pagehide 时记录原地址与完整草稿；隐私模式禁用存储时仍可按已提交 URL 浏览。 */
export function rememberSearchOnExit(term: string) {
  try { sessionStorage.setItem(key, JSON.stringify({address: location.href, term})) }
  catch { /* 浏览器可能禁止访问会话存储。 */ }
}

/** 在 BrowserRouter 读取地址前恢复同一列表的重载，直接打开链接和前进后退均使用目标地址。 */
export function restoreSearchOnReload() {
  try {
    const saved = sessionStorage.getItem(key)
    sessionStorage.removeItem(key)
    const navigation = performance.getEntriesByType('navigation')[0] as PerformanceNavigationTiming | undefined
    if (!saved || navigation?.type !== 'reload' || location.pathname !== '/candidates') return
    const draft = JSON.parse(saved)
    if (draft?.address !== location.href || typeof draft.term !== 'string') return
    const url = new URL(location.href)
    if (draft.term) url.searchParams.set('q', draft.term)
    else url.searchParams.delete('q')
    url.searchParams.delete('page')
    history.replaceState(history.state, '', url)
  } catch { /* 暂存值无效或不可读时从当前 URL 正常启动。 */ }
}
