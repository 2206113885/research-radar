// 导航外壳跨页面保留一份任务列表订阅，因此用户在资源页也能看到提交后的刷新。
import { useEffect, useRef } from 'react'
import { Link, NavLink, Outlet, Route, Routes, useLocation } from 'react-router'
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
import { Library } from './pages/Library'
import { WorkTasks } from './components/WorkTasks'
const nav = [
  { href:'/', label:'科研工作台', mark:'home', paths:['/'] },
  { href:'/scan-console', label:'资源发现', mark:'discover', paths:['/scan-console','/scans','/runs','/literature'] },
  { href:'/library', label:'科研资源库', mark:'library', paths:['/library','/candidates','/papers','/resources'] },
  { href:'/research', label:'研究机会', mark:'research', paths:['/research'] },
  { href:'/my-research', label:'我的研究', mark:'projects', paths:['/my-research'] },
  { href:'/ai', label:'设置', mark:'settings', paths:['/ai','/settings'] }
] as const
const subnav = {
  discover: [['/scan-console','自主扫描'],['/literature','相关文献'],['/runs','运行历史']],
  library: [['/library','综合检索'],['/candidates','数据集'],['/papers','论文雷达'],['/resources','科研仓库']],
  settings: [['/ai','AI 模型'],['/settings','监控配置']]
} as const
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
  const section = nav.find(item=>item.paths.some(path=>location.pathname===path ||
    path!=='/' && location.pathname.startsWith(path+'/')))
  const children = section?.mark && Object.hasOwn(subnav,section.mark)
    ? subnav[section.mark as keyof typeof subnav] : undefined
  const term = new URLSearchParams(location.search).get('q')
  useEffect(() => { document.title = (section?.label ?? '科研工作台') + ' · Research Radar' }, [section])
  return <div className="shell">
    <a className="skip" href="#main">跳至页面内容</a>
    <aside className="sidebar">
      <Link className="brand" to="/" aria-label="Research Radar 首页">
        <span className="radar-mark" aria-hidden="true" />
        <span className="wordmark">Research <span>Radar</span></span>
      </Link>
      <nav aria-label="工作台导航">{nav.map(item=><Link key={item.href} to={item.href}
        className={item===section?'active':undefined} aria-current={item===section?'page':undefined}>
        <span className={'nav-icon glyph-'+item.mark} aria-hidden="true"/>
        {item.label}
      </Link>)}</nav>
      <div className="side-foot">
        <span className="dot" /> 本机工作台
        <small>V0.4.10.2</small>
      </div>
    </aside>
    <div className="workspace">
      <div className="topbar">
        <span>{section?.label ?? '科研工作台'}</span>
        <Link to="/library" className="header-search">查找研究资料</Link>
        <WorkTasks/>
      </div>
      <main id="main" tabIndex={-1}>
        {children && <nav className="subnav" aria-label={section?.label+'栏目'}>
          {children.map(([url,title])=><NavLink key={url} to={url+(term&&section?.mark==='library'
            ? '?'+new URLSearchParams({q:term}) : '')}>{title}</NavLink>)}
        </nav>}
        <Outlet context={registry} />
      </main>
    </div>
  </div>
}
export default function App() {
  return <Routes>
    <Route element={<Layout />}>
      <Route index element={<Overview />} />
      <Route path="library" element={<Library/>}/>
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
