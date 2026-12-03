// 列表负责发现当前活跃任务，单项查询负责订阅被选中的运行，切页自动取消。
import { useSearchParams, Link } from 'react-router'
import { useTask } from '../api/queries'
import { Heading, Result, time } from '../components/Common'
import { useRegistry, TaskView, StartScan, states } from '../components/Monitoring'
export function Scans() {
  const list = useRegistry(), [params] = useSearchParams()
  const id = params.get('task') ?? list.data?.active?.runId ?? list.data?.finished[0]?.runId
  const selected = useTask(id)
  return <>
    <Heading title="扫描任务">
      <StartScan />
    </Heading>
    <Result query={list}>{data => <>
      {data.active && data.active.runId !== id && <p>
        <Link to={'?task=' + data.active.runId}>查看当前活跃任务</Link>
      </p>}
      {id ? <Result query={selected}>{t => <TaskView t={t} />}</Result> : <p className="notice">本进程尚无扫描任务。</p>}
      <section className="panel">
        <div className="section-head">
          <h2>已结束任务</h2>
        </div>
        {data.finished.map(t => <div className="list-row" key={t.runId}>
          <Link to={'?task=' + t.runId}>{states[t.state] ?? t.state} · {time(t.endedAt)}</Link>
          <p className="mono">{t.runId}</p>
        </div>)}
        {!data.finished.length && <p className="notice">尚无终态记录</p>}
      </section>
      <p className="hint">此列表随服务重启清空。已提交事件保存在运行历史中。</p>
    </>}</Result>
  </>
}
