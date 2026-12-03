// 有效配置由后端按调用时实际词表和业务预算生成；失败保留来源错误。
import { useConfig } from '../api/queries'
import { Heading, Result, Badge, Fields } from '../components/Common'
export function Settings() {
  const config = useConfig()
  return <>
    <Heading title="监控配置">
      <Badge>只读</Badge>
    </Heading>
    <Result query={config}>{c => <>
      <section className="panel padded">
        <div className="row-top">
          <h2>有效关键词</h2>
          <Badge>{c.keywordCount} 个 · {c.keywordSource}</Badge>
        </div>
        <div className="chips">{c.keywords.map(k => <span key={k}>{k}</span>)}</div>
      </section>
      <section className="panel padded">
        <h2>采集预算</h2>
        <div className="source-grid">{c.sources.map(s => <div className="source" key={s.channel}>
          <h3>{s.channel}</h3>
          <Fields rows={[['每页容量', s.pageSize + ' 条'], ['逻辑页上限', s.maxPages + ' 页']]} />
        </div>)}</div>
        <Fields rows={[
          ['查询时间窗口', c.windowHours + ' 小时'],
          ['单次请求超时', c.requestTimeoutSeconds + ' 秒'],
          ['单来源总时限', c.sourceTimeoutSeconds + ' 秒'],
          ['每来源额外尝试', c.extraAttemptsPerSource + ' 次'],
          ['每页最多重试', c.maxRetriesPerPage + ' 次']
        ]} />
      </section>
      <section className="panel padded">
        <h2>运行条件</h2>
        <Fields rows={[['Web 写入', c.scanEnabled ? '已启用' : '已关闭'], ['所需关系模型', c.requiredModelVersion]]} />
      </section>
    </>}</Result>
  </>
}
