// 导航外壳跨页面保留一份任务列表订阅，因此用户在资源页也能看到提交后的刷新。
import { useEffect, useRef } from 'react'
import { NavLink, Outlet, Route, Routes, useLocation } from 'react-router'
import { useQueryClient } from '@tanstack/react-query'
import { refreshHistory, useTasks } from './api/queries'
import { Overview } from './pages/Overview'
import { Candidates, CandidateDetail } from './pages/Candidates'
import { Runs, RunDetail } from './pages/Runs'
import { Scans } from './pages/Scans'
import { MyResearch } from './pages/MyResearch'
import { ScanConsole } from './pages/ScanConsole'
import { Settings } from './pages/Settings'
import { Papers } from './pages/Papers'
import { PaperDetail } from './pages/PaperDetail'
import { AiSettings } from './pages/AiSettings'
import { Resources, ResourceDetail } from './pages/Resources'
import { Research } from './pages/Research'
import { Literature } from './pages/Relations'
const nav = [
  ['/', '监控总览', '◉'],
  ['/candidates', '资源检索', '⌕'],
  ['/resources', '科研资源', '▦'],
  ['/my-research', '我的科研', '◇'],
  ['/research', '科研机会', '↗'],
  ['/literature', '相关文献', '⌗'],
  ['/papers', '论文雷达', '▤'],
  ['/scan-console', '自主扫描', '▷'],
  ['/scans', '扫描任务', '◎'],
  ['/runs', '运行历史', '≡'],
  ['/ai', 'AI 模型', '◇'],
  ['/settings', '监控配置', '⚙']
] as const
function Layout() {
  const registry = useTasks(), client = useQueryClient(), previous = useRef<string | undefined>(undefined)
  const location = useLocation(), latest = registry.data?.finished[0]?.runId
  useEffect(() => {
    if (!registry.data) return
    if (previous.current !== undefined && previous.current !== (latest ?? '')) {
      void refreshHistory(client)
      void client.invalidateQueries({ queryKey: ['scans', 'item'] })
    }
    previous.current = latest ?? ''
  }, [client, latest, registry.data])
  const section = nav.find(([path]) => path === '/' ? path === location.pathname : location.pathname.startsWith(path))?.[1]
  useEffect(() => { document.title = (section ?? '工作台') + ' · Research Radar' }, [section])
  return <div className="shell">
    <a className="skip" href="#main">跳至页面内容</a>
    <aside className="sidebar">
      <div className="brand">
        <span className="radar-mark" aria-hidden="true" />
        <span className="wordmark">Research
          <span>Radar</span>
        </span>
      </div>
      <nav aria-label="工作台导航">{nav.map(([path, label, icon]) => <NavLink key={path} to={path} end={path === '/'}>
        <span className="nav-icon" aria-hidden="true">{icon}</span>
        {label}
      </NavLink>)}</nav>
      <div className="side-foot">
        <span className="dot" /> 本机工作台
        <small>V0.4.9.1</small>
      </div>
    </aside>
    <div className="workspace">
      <div className="topbar">
        <span>科研工作台
          <span aria-hidden="true"> / </span>
          <b>{section}</b>
        </span>
        <span className="local">127.0.0.1</span>
      </div>
      <main id="main" tabIndex={-1}>
        <Outlet context={registry} />
      </main>
    </div>
  </div>
}
export default function App() {
  return <Routes>
    <Route element={<Layout />}>
      <Route index element={<Overview />} />
      <Route path="candidates" element={<Candidates />} />
      <Route path="candidates/:id" element={<CandidateDetail />} />
      <Route path="resources" element={<Resources />} />
      <Route path="resources/:id" element={<ResourceDetail />} />
      <Route path="my-research" element={<MyResearch />} />
      <Route path="research" element={<Research />} />
      <Route path="literature" element={<Literature />} />
      <Route path="papers" element={<Papers />} />
      <Route path="papers/:id/:version" element={<PaperDetail />} />
      <Route path="scan-console" element={<ScanConsole />} />
      <Route path="scans" element={<Scans />} />
      <Route path="runs" element={<Runs />} />
      <Route path="runs/:runId" element={<RunDetail />} />
      <Route path="ai" element={<AiSettings />} />
      <Route path="settings" element={<Settings />} />
    </Route>
  </Routes>
}
