// 根节点只创建一个查询客户端。浏览器地址决定页面，所有正式业务数据均通过同源 API 取得。
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import App from './App'
import './styles.css'
import { restoreSearchOnReload } from './searchReload'
restoreSearchOnReload()
const client = new QueryClient({ defaultOptions: { queries: { staleTime: 5000, retry: false }, mutations: { retry: false } } })
const root = document.getElementById('root')
if (root) createRoot(root).render(<QueryClientProvider client={client}>
  <BrowserRouter>
    <App />
  </BrowserRouter>
</QueryClientProvider>)
