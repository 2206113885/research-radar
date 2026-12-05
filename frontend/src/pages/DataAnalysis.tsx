// 数据集与资源详情共用分析区域。平台证据和本地统计沿独立查询键读取，单元格按文本渲染。
import { Link, useSearchParams } from 'react-router'
import { uuid } from '../api/knowledge'
import { KnowledgeActions } from '../components/KnowledgeActions'
import { useEffect, useId, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ApiError, request } from '../api/client'
import { bool, list, nullable, num, object, shape, str } from '../api/decode'
import { External, Operation, Problem, time } from '../components/Common'

const target = shape({ platform: str, id: str, path: str, revision: str, doi: str })
const summary = shape({ id: str, kind: str, at: str, status: nullable(str), fileId: nullable(str) })
const overview = shape({ enabled: bool, busy: bool, importDirectory: str, history: shape({
  targets: list(target), inspections: list(summary), files: list(summary), reports: list(summary)
}) })
const entry = shape({ path: str, type: str, bytes: nullable(num), objectSha: str, checksum: str, downloadable: bool, format: str })
const evidence = shape({ uri: str, fetchedAt: str, httpStatus: num, sha256: str, body: str, links: list(str), failure: str })
const manifest = shape({ target, revision: str, license: str, fetchedAt: str, files: list(entry),
  limits: list(str), evidence: list(evidence) })
const viewer = shape({ repository: str, fetchedAt: str, binding: str, config: str, split: str, evidence: list(evidence), limits: list(str) })
const file = shape({ id: str, at: str, data: shape({ name: str, format: str, bytes: num, sha256: str,
  acquisition: str, revision: str, original: str, verification: str, license: str, platform: str }) })
const importOptions = list(shape({ name: str, bytes: num }))
const task = shape({ active: bool, action: str, failure: str, elapsedMillis: nullable(num) })
const statusLabels: Record<string,string> = { complete: '完整文件', limited: '有限分析', failed: '分析失败' }
const actionLabels: Record<string,string> = { profile: '运行 EDA', file: '获取及核验文件', viewer: '查询 Dataset Viewer', manifest: '查询文件清单' }
type Selection = { section: 'inspections' | 'files' | 'reports', id: string }

/** 只恢复同资源、同事件类型的内部 UUID，历史 URL 无效时保留普通入口。 */
function selectionKey(value: string | null): Selection | null {
  const [section, id, extra] = (value ?? '').split(':')
  return extra === undefined && (section === 'inspections' || section === 'files' || section === 'reports')
    && id && uuid(id) ? { section, id } : null
}

function jobSection(action: string): Selection['section'] {
  if (action.startsWith('analyze/')) return 'reports'
  if (action.startsWith('download/') || action.startsWith('import/')) return 'files'
  return 'inspections'
}

/** 明确操作后再挂载查询，保留两个详情页各自的加载周期。 */
export function DataAnalysisPanel({kind, id}: {kind: 'resource' | 'candidate', id: string}) {
  const [params]=useSearchParams()
  const linked = selectionKey(params.get('data'))
  const pending = selectionKey(params.get('dataJob'))
  const [expanded, setExpanded] = useState<boolean | null>(null)
  const open = expanded ?? (!!linked || !!pending || params.get('step') === 'data')
  return <section className="panel" id="investigation-data">
    <h2>数据分析</h2>
    {!open && <p className="hint">查看固定版本的文件、字段和分析报告。可先从文件清单开始。</p>}
    <button aria-expanded={open} onClick={() => setExpanded(!open)}>{open ? '收起数据分析' : '打开数据分析'}</button>
    {open && <DataAnalysis path={'data-analysis/' + kind + '/' + encodeURIComponent(id)} owner={kind + ':' + id}
      linked={linked} pending={pending}/>}
  </section>
}

/** URL 同时记录上一个已打开的证据和已接纳的任务。服务重启后仍可按该编号核对持久记录。 */
function DataAnalysis({path, owner, linked, pending}: {path: string, owner: string, linked:Selection|null, pending:Selection|null}) {
  const cache = useQueryClient()
  const [page, setPage] = useState(0)
  const [, setParams] = useSearchParams()
  const [submitted, setSubmitted] = useState('')
  const jobId = pending?.id ?? ''
  function setSelection(selected: Selection) {
    setParams(previous => {
      const next = new URLSearchParams(previous)
      next.set('data', selected.section + ':' + selected.id)
      next.delete('dataJob')
      return next
    }, { preventScrollReset: true })
  }
  const data = useQuery({ queryKey: ['data-analysis', path, page],
    queryFn: ({signal}) => request(path + '?page=' + page, overview, {signal}),
    refetchInterval: query => query.state.data?.busy ? 1000 : false })
  const job = useQuery({ queryKey: ['eda-job', jobId], enabled: !!jobId,
    queryFn: ({signal}) => request('data-analysis/jobs/' + jobId, task, {signal}),
    refetchInterval: query => query.state.data?.active ? 800 : false })
  // 进程任务登记过期后，仍用相同 ID 请求持久化结果。只有能读到记录才视为完成。
  const lostJob = job.error instanceof ApiError && job.error.status === 404
  const checkRecord = !!pending && (!!job.data && !job.data.active && !job.data.failure || lostJob)
  const recorded = useQuery({ queryKey: ['eda-detail', path, pending?.section, pending?.id], enabled: checkRecord,
    queryFn: ({signal}) => request(path + '/' + pending?.section + '/' + pending?.id, object, {signal}) })
  const start = useMutation({ mutationFn: (action: string) =>
    request(path + '/' + action, shape({id: str}), {method: 'POST', status: 202}),
    retry: false, onSuccess: (next, action) => {
      setPage(0)
      setParams(previous => {
        const params = new URLSearchParams(previous)
        params.set('dataJob', jobSection(action) + ':' + next.id)
        return params
      }, { replace: true, preventScrollReset: true })
    } })
  const section = pending?.section
  const committed = recorded.isSuccess
  useEffect(() => {
    if (!committed || !jobId || !section) return
    void cache.invalidateQueries({queryKey: ['data-analysis', path]})
    void cache.invalidateQueries({queryKey: ['research/sources/' + owner.replace(':', '/')]})
    // 使用当前 URL 核对任务仍是用户最后选择的任务，旧响应不能覆盖新的证据。
    setParams(previous => {
      if (previous.get('dataJob') !== section + ':' + jobId) return previous
      const next = new URLSearchParams(previous)
      next.set('data', section + ':' + jobId)
      next.delete('dataJob')
      return next
    }, { replace: true, preventScrollReset: true })
  }, [cache, committed, jobId, owner, path, section, setParams])
  const run = (action: string) => {
    setSubmitted(action.split('/')[0] ?? '')
    start.mutate(action)
  }
  const selected = linked
  const detail = useQuery({ queryKey: ['eda-detail', path, selected?.section, selected?.id], enabled: !!selected,
    queryFn: ({signal}) => request(path + '/' + selected?.section + '/' + selected?.id, object, {signal}) })
  const imports = useQuery({ queryKey: ['eda-imports'],
    queryFn: ({signal}) => request('data-analysis/imports', importOptions, {signal}) })
  if (data.isError) return <Problem error={data.error}/>
  if (!data.data) return <p>正在读取数据分析历史…</p>
  const {enabled, busy, history, importDirectory} = data.data
  const working = busy || start.isPending || !!job.data?.active || (!!jobId && job.isPending && !job.isError)
  const disabled = !enabled || working
  const action = job.data?.action ?? (submitted === 'analyze' ? 'profile' : submitted === 'import' || submitted === 'download' ? 'file' : submitted)
  return <>
    {!enabled && <p>工作台当前以只读模式运行。</p>}
    <div className="actions">
      {history.targets.map((source, i) => <button key={source.platform + source.id} disabled={disabled}
        onClick={() => run('manifest/' + i)}>查询 {source.platform} 文件清单 · {source.path || source.id}</button>)}
      {history.targets.some(source => source.platform === 'Hugging Face') &&
        <button disabled={disabled} onClick={() => run('viewer')}>查询 Dataset Viewer</button>}
    </div>
    <details className="import-help">
      <summary>从本机导入数据文件</summary>
      <p>将单个 CSV、JSONL、JSON 或 Parquet 普通文件放入启动目录下的 <code>{importDirectory}</code>，最大 100 MiB。
        目录使用 0700 权限。符号链接和多重硬链接不会列出。</p>
      <button onClick={() => { void imports.refetch() }}>刷新导入列表</button>
      {imports.isError && <Problem error={imports.error}/>}
      <ImportPicker options={imports.data ?? []} disabled={disabled} run={run}/>
    </details>
    {(working || job.data?.failure || recorded.isPending && checkRecord) &&
      <Operation action={actionLabels[action] ?? '数据分析'} stage={job.data?.failure ? '执行失败' : '正在处理'}
        active={working} id={jobId} elapsed={job.data?.elapsedMillis}>
        {job.data?.failure && <p role="alert">{job.data.failure}</p>}
        {busy && !jobId && <p>有其他资源正在处理，请等待该任务完成。</p>}
      </Operation>}
    {start.isError && <Problem error={start.error}/>}
    {job.isError && !lostJob && <Problem error={job.error}/>}
    {recorded.isError && <Problem error={recorded.error}/>}
    <h3>数据分析历史</h3>
    <div className="actions">
      {(['inspections', 'files', 'reports'] as const).flatMap(section =>
        history[section].map(row => <button key={row.id} aria-pressed={selected?.id === row.id}
          onClick={() => setSelection({section, id: row.id})}>
          {row.kind === 'manifest' ? '文件清单' : row.kind === 'viewer' ? 'Viewer' : row.kind === 'file' ? '登记文件' :
            statusLabels[row.status ?? ''] ?? '分析报告'} · {time(row.at)}
        </button>))}
    </div>
    {(page > 0 || [history.inspections, history.files, history.reports].some(rows => rows.length === 10)) && <div className="actions">
      <button disabled={!page} onClick={() => setPage(page - 1)}>上一页历史</button>
      <button disabled={history.inspections.length < 10 && history.files.length < 10 && history.reports.length < 10}
        onClick={() => setPage(page + 1)}>下一页历史</button>
    </div>}
    {detail.isError && <Problem error={detail.error}/>}
    {detail.data && selected && <DataDetail key={selected.id} selected={selected} payload={detail.data}
      path={path} owner={owner} disabled={disabled} run={run} options={imports.data ?? []}/>}
  </>
}

/** 文件名在服务器控制的列表中选择；hex 仅用于传送 Unicode 字节。 */
function ImportPicker({options, disabled, run, proof}: {
  options: ReturnType<typeof importOptions>, disabled: boolean, run: (action: string) => void, proof?: string
}) {
  const [name, setName] = useState('')
  const selectId = useId()
  if (!options.length) return <p className="hint">目录中暂无符合格式及链接要求的普通文件。</p>
  const valid = options.some(item => item.name === name && item.bytes <= 100 * 1024 * 1024)
  return <div className="actions">
    <label htmlFor={selectId}>导入文件</label>
    <select id={selectId} value={name} onChange={event => setName(event.target.value)}>
      <option value="">选择本地文件</option>
      {options.map(item => <option key={item.name} disabled={item.bytes > 100 * 1024 * 1024}>
        {item.name}
      </option>)}
    </select>
    <button disabled={disabled || !valid} onClick={() => {
      const encoded = Array.from(new TextEncoder().encode(name), byte => byte.toString(16).padStart(2,'0')).join('')
      run('import/' + encoded + (proof ? '/' + proof : ''))
    }}>{proof ? '导入并核对所选条目' : '登记本地文件'}</button>
  </div>
}

/** 原始响应只显示为文本。尺寸、字段、字面值、HTML 和 URL 都不会创建媒体或链接。 */
function DataDetail({selected, payload, path, owner, disabled, run, options}: {
  selected: Selection, payload: Record<string,unknown>, path: string, owner: string,
  disabled: boolean, run: (action: string) => void, options: ReturnType<typeof importOptions>
}) {
  try {
    if (selected.section === 'reports') return <>
      <KnowledgeActions kind="EDA" identity={selected.id} label="EDA 报告"/>
      <Link className="button" to={'/research?' + new URLSearchParams({ resource: owner, evidence: 'd' + selected.id })}>
        将此报告用于科研评价
      </Link>
      <Profile payload={payload} url={'/api/v1/' + path + '/reports/' + selected.id}/>
    </>
    if (selected.section === 'files') {
      const stored = file(payload)
      const f = stored.data
      return <section><h3>{f.name}</h3>
        <p>{f.format.toUpperCase()} · {f.bytes.toLocaleString()} 字节 · {f.acquisition === 'official' ? '官方获取' : '手工导入'} · {time(stored.at)}</p>
        <p>版本 {f.revision || '待核对'} · 许可证 {f.license || '未报告'} · 原始标识 {f.original}</p>
        <p><code>{f.sha256}</code> · {f.verification}</p>
        <KnowledgeActions kind="DATA_FILE" identity={selected.id} label="数据文件版本"/>
        <button disabled={disabled} onClick={() => run('analyze/' + selected.id)}>启动 EDA</button>
      </section>
    }
    if ('files' in payload) return <FileManifest data={manifest(payload)} id={selected.id}
      disabled={disabled} run={run} options={options}/>
    return <ViewerDetails data={viewer(payload)} id={selected.id} disabled={disabled} run={run}/>
  } catch (error) { return <Problem error={error instanceof Error ? error : new Error('数据详情无法读取')}/> }
}

function FileManifest({data, id, disabled, run, options}: {
  data: ReturnType<typeof manifest>, id: string, disabled: boolean,
  run: (action: string) => void, options: ReturnType<typeof importOptions>
}) {
  const [page, setPage] = useState(0)
  const [bind, setBind] = useState<number | null>(null)
  const [filter, setFilter] = useState('')
  const [dataOnly, setDataOnly] = useState(false)
  // 筛选仅改变显示位置，下载和绑定继续发送原始清单序号。
  const matches = data.files.map((row, index) => ({ row, index })).filter(({row}) =>
    (!dataOnly || !!row.format) && row.path.toLocaleLowerCase().includes(filter.trim().toLocaleLowerCase()))
  return <section>
    <h3>{data.target.platform} 文件清单</h3>
    <p>版本 {data.revision || '未核对'} · 获取时间 {time(data.fetchedAt)} · 许可证 {data.license || '未报告'} · {data.files.length} 个条目</p>
    {data.limits.map(line => <p key={line}>{line}</p>)}
    <div className="actions">
      <label>查找文件 <input type="search" value={filter} placeholder="路径或文件名"
        onChange={event => { setFilter(event.target.value); setPage(0) }}/></label>
      <label><input type="checkbox" checked={dataOnly}
        onChange={event => { setDataOnly(event.target.checked); setPage(0) }}/> 仅可分析格式</label>
      <span className="hint">{matches.length} 个匹配</span>
    </div>
    {!matches.length && <p className="notice">没有匹配的文件。可缩短关键词或清除格式筛选。</p>}
    <div className="overflow-auto"><table><thead><tr><th>文件</th><th>类型</th><th>字节</th><th>平台校验</th><th>操作</th></tr></thead>
      <tbody>{matches.slice(page * 25, (page + 1) * 25).map(({row, index}) => {
        const fixedHub = hubFile(data, row)
        return <tr key={row.path}><td>{row.path}</td><td>{row.type}{row.format && ' · ' + row.format}</td><td>{row.bytes ?? '未提供'}</td>
          <td><code>{row.checksum || row.objectSha || '未提供'}</code></td><td>
            <div className="file-actions">
              {row.downloadable && <button disabled={disabled} onClick={() => run('download/' + id + '/' + index)}>获取此文件</button>}
              {fixedHub && <External url={fixedHub} label="打开固定版本"/>}
              {row.format && row.bytes !== null && !['directory','submodule','symlink','unknown'].includes(row.type) &&
                <button disabled={disabled || row.bytes > 100 * 1024 * 1024} onClick={() => setBind(index)}>绑定本地文件</button>}
              {row.format && row.bytes !== null && row.bytes > 100 * 1024 * 1024 && <small>超出 100 MiB 导入限制</small>}
            </div>
          </td></tr>
      })}</tbody>
    </table></div>
    {matches.length > 25 && <div className="actions">
      <button disabled={!page} onClick={() => setPage(page - 1)}>上一页文件</button>
      <button disabled={(page + 1) * 25 >= matches.length} onClick={() => setPage(page + 1)}>下一页文件</button>
    </div>}
    {bind !== null && <div><p>绑定目标 {data.files[bind]?.path}</p>
      <p className="hint">取得对应版本文件后，在本机导入区登记并与该清单对照。</p>
      <ImportPicker key={bind} options={options} disabled={disabled} run={run} proof={id + '/' + bind}/></div>}
    <Evidence data={data.evidence}/>
  </section>
}

/** 仅为可信 Hub 仓库、固定修订和普通文件重建浏览器链接。 */
function hubFile(data: ReturnType<typeof manifest>, entry: ReturnType<typeof manifest>['files'][number]) {
  if (data.target.platform !== 'Hugging Face' || !/^[a-z\d_.-]+\/[a-z\d_.-]+$/i.test(data.target.path)
    || data.target.path.split('/').some(part => part === '.' || part === '..')
    || !/^[a-f\d]{40}$/i.test(data.revision) || !['file', 'lfs'].includes(entry.type)) return null
  const parts = entry.path.split('/')
  if (parts.some(part => !part || part === '.' || part === '..' || part.includes('\\'))) return null
  return 'https://huggingface.co/datasets/' + data.target.path + '/resolve/' + data.revision + '/' +
    parts.map(encodeURIComponent).join('/')
}

function ViewerDetails({data, id, disabled, run}: {
  data: ReturnType<typeof viewer>, id: string, disabled: boolean, run: (action: string) => void
}) {
  const splitProof = data.evidence.find(item => new URL(item.uri).pathname === '/splits' && item.httpStatus === 200)
  let splits: {config: string, split: string}[] = []
  try { if (splitProof) splits = list(shape({config: str, split: str}))(object(JSON.parse(splitProof.body)).splits) }
  catch { /* 原始格式异常仍可通过响应证据查看。 */ }
  return <section><h3>Dataset Viewer 平台计算</h3>
    <p>{data.repository} · {data.binding} · {time(data.fetchedAt)}</p>
    {data.limits.map((line,i) => <p key={i}>{line}</p>)}
    <ViewerOverview data={data.evidence}/>
    {data.config && <p>Config {data.config} · Split {data.split}</p>}
    <div className="actions">{splits.slice(0,100).map((pair,i) =>
      <button key={i} disabled={disabled} onClick={() => run('viewer/' + id + '/' + i)}>
        查看 {pair.config} / {pair.split} 字段、样本和统计
      </button>)}</div>
    {splits.length > 100 && <p>界面提供前 100 个分割入口，其余分割仍见响应原文。</p>}
    <Evidence data={data.evidence}/>
  </section>
}

/** 平台已返回的规模和列结构直接展示，样本与统计原文仍留在可展开证据内。 */
function ViewerOverview({data}: {data: ReturnType<typeof evidence>[]}) {
  return <>{data.filter(item => new URL(item.uri).hostname === 'datasets-server.huggingface.co').map((item,i) => {
    try {
      const response = object(JSON.parse(item.body))
      const pending = Array.isArray(response.pending) ? response.pending.length : null
      const failed = Array.isArray(response.failed) ? response.failed.length : null
      const size = response.size ? object(response.size) : null
      const dataset = size?.dataset ? object(size.dataset) : null
      const features = Array.isArray(response.features) ? response.features.map(object) : []
      return <div key={i}>
        {(pending !== null || failed !== null || response.partial === true) &&
          <p>{new URL(item.uri).pathname} · 待计算 {pending ?? '未报告'} · 失败 {failed ?? '未报告'}
            {response.partial === true && ' · 平台结果覆盖不完整'}</p>}
        {dataset && <p>平台报告的总行数 {String(dataset.num_rows ?? '未提供')} · 原始字节 {String(dataset.num_bytes_original_files ?? '未提供')}
          {' · Parquet 字节 '}{String(dataset.num_bytes_parquet_files ?? '未提供')}</p>}
        {features.length > 0 && <div className="overflow-auto"><table>
          <thead><tr><th>Viewer 字段</th><th>平台类型</th></tr></thead>
          <tbody>{features.slice(0,200).map((feature,index) =>
            <tr key={index}><td>{String(feature.name)}</td><td>{JSON.stringify(feature.type)}</td></tr>)}</tbody>
        </table></div>}
      </div>
    } catch { return null }
  })}</>
}

function Evidence({data}: {data: ReturnType<typeof evidence>[]}) {
  return <div>{data.map((item,i) => <details key={i} className="evidence">
    <summary>{new URL(item.uri).pathname} · {item.httpStatus ? 'HTTP ' + item.httpStatus : item.failure} · {time(item.fetchedAt)}</summary>
    <p>{item.uri} · SHA-256 <code>{item.sha256}</code></p>
    {item.links.map((link,index) => <p key={index}>{link}</p>)}
    <pre className="overflow-auto max-h-96 whitespace-pre-wrap">{pretty(item.body)}</pre>
  </details>)}</div>
}

function pretty(raw: string) {
  try { return JSON.stringify(JSON.parse(raw),null,2) } catch { return raw }
}

function Profile({payload, url}: {payload: Record<string,unknown>, url: string}) {
  const analyzed = object(payload.analysis)
  const input = file(payload.file)
  const columns = Array.isArray(analyzed.columns) ? analyzed.columns.map(object) : []
  const rows = Array.isArray(analyzed.preview) ? analyzed.preview : []
  return <section>
    <h3>{input.data.name} · {statusLabels[str(analyzed.status)]}</h3>
    <p>{input.data.revision || '版本待核对'} · SHA-256 <code>{input.data.sha256}</code></p>
    {analyzed.error ? <p role="alert">{String(analyzed.error)}</p> :
      <p>{String(analyzed.scope)} · {num(analyzed.rows).toLocaleString()} 行 · {num(analyzed.columnCount)} 列 · 重复行 {num(analyzed.duplicateRows)}</p>}
    <p>{String(analyzed.method)}</p>
    <div className="actions"><a href={url} download="data-analysis.json">导出 JSON</a>
      <a href={url + '?format=markdown'} download="data-analysis.md">导出 Markdown</a></div>
    {columns.length > 0 && <div className="overflow-auto"><table>
      <thead><tr><th>字段</th><th>解析类型</th><th>Null</th><th>不同值</th><th>统计</th></tr></thead>
      <tbody>{columns.map((column,i) => <tr key={i}><td>{str(column.name)}{column.researchFieldHint === true && ' · 研究字段线索'}</td>
        <td>{str(column.type)}</td><td>{num(column.nulls)}{typeof column.nullRatio === 'number' && ' · ' + (column.nullRatio*100).toFixed(2)+'%'}</td>
        <td>{column.distinct == null ? '未计算' : num(column.distinct)}</td>
        <td><ColumnStatistics column={column}/></td></tr>)}</tbody>
    </table></div>}
    {rows.length > 0 && <details><summary>前 {rows.length} 行预览（每格至多 160 字符）</summary>
      <div className="overflow-auto"><table><thead><tr>{columns.map((col,i) => <th key={i}>{str(col.name)}</th>)}</tr></thead>
        <tbody>{rows.map((row,i) => <tr key={i}>{list(nullable(str))(row).map((value,j) =>
          <td key={j}>{value === null ? <i>Null</i> : value === '' ? <i>空字符串</i> : value}</td>)}</tr>)}</tbody>
      </table></div>
    </details>}
  </section>
}

/** 常见聚合与缺失率直接可读。高级详情保留分析引擎返回的原始统计。 */
function ColumnStatistics({column}: {column: Record<string,unknown>}) {
  const numeric = column.numeric && typeof column.numeric === 'object' ? object(column.numeric) : {}
  const arrays = column.list && typeof column.list === 'object' ? object(column.list) : {}
  const measures = [['均值', numeric.mean], ['中位数', numeric.median], ['总体标准差', numeric.populationStddev],
    ['数组元素', arrays.elements], ['空数组', arrays.empty]] as const
  const ratio = typeof column.nullRatio === 'number' ? column.nullRatio : 0
  return <><dl className="column-statistics">{measures.filter(([, value]) => typeof value === 'number')
    .map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{Number(value).toLocaleString(undefined, {maximumFractionDigits:6})}</dd></div>)}</dl>
    {ratio > 0 && <meter min={0} max={1} value={ratio} aria-label="字段缺失率"/>}
    <details><summary>核对列统计原文</summary><pre className="whitespace-pre-wrap">{JSON.stringify(column,null,2)}</pre></details></>
}
