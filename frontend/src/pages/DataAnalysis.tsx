// 数据集与资源详情共用分析区域。平台证据和本地统计沿独立查询键读取，单元格按文本渲染。
import { Link, useLocation, useSearchParams } from 'react-router'
import { uuid } from '../api/knowledge'
import { KnowledgeActions } from '../components/KnowledgeActions'
import { useEffect, useId, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ApiError, request } from '../api/client'
import { bool, dict, list, nullable, num, object, shape, str } from '../api/decode'
import { External, Operation, Problem, shortFingerprint, time } from '../components/Common'
import { trackTask } from '../components/WorkTasks'
import { versionScope, versionStates } from '../api/investigationScope'

const target = shape({platform:str,id:str,path:str,revision:str,doi:str,
  snapshot:nullable(str),versionLabel:nullable(str)})
const summary = shape({ id: str, kind: str, at: str, status: nullable(str), fileId: nullable(str) })
const overview = shape({ enabled: bool, busy: bool, importDirectory: str, history: shape({
  targets:list(target),inspections:list(summary),files:list(summary),reports:list(summary),
  analysisVersion:str,reportVersions:dict(str)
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

/** 数据阶段由调查空间挂载，报告和后台任务沿用 URL 中已核对的身份。 */
export function DataAnalysisPanel({kind, id}: {kind: 'resource' | 'candidate', id: string}) {
  const [params]=useSearchParams()
  const linked = selectionKey(params.get('data'))
  const pending = selectionKey(params.get('dataJob'))
  const scope=versionScope(kind,params)
  return <section className="data-workspace" id="investigation-data">
    <h2>数据分析</h2>
    <DataAnalysis key={id+':'+scope.query} path={'data-analysis/' + kind + '/' + encodeURIComponent(id)} owner={kind + ':' + id}
      linked={linked} pending={pending} scope={scope}/>
  </section>
}

/** URL 同时记录上一个已打开的证据和已接纳的任务。服务重启后仍可按该编号核对持久记录。 */
function DataAnalysis({path,owner,linked,pending,scope}: {
  path:string,owner:string,linked:Selection|null,pending:Selection|null,scope:ReturnType<typeof versionScope>
}) {
  const cache = useQueryClient()
  const location=useLocation()
  const [page, setPage] = useState(0)
  const [, setParams] = useSearchParams()
  const [submitted, setSubmitted] = useState('')
  const mounted=useRef(false)
  useEffect(()=>{
    mounted.current=true
    return ()=>{mounted.current=false}
  },[])
  const jobId = pending?.id ?? ''
  function setSelection(selected: Selection) {
    setParams(previous => {
      const next = new URLSearchParams(previous)
      next.set('data', selected.section + ':' + selected.id)
      next.delete('dataJob')
      return next
    }, { preventScrollReset: true })
  }
  const report=linked?.section==='reports'?linked.id:''
  const data = useQuery({ queryKey: ['data-analysis', path, page, scope.query, report],
    queryFn: ({signal}) => request(path+'?page='+page+(scope.query?'&'+scope.query:'')+(report?'&report='+report:''),overview,{signal}),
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
      const group=jobSection(action)
      const returnTo=new URLSearchParams(location.search)
      returnTo.set('step','data');returnTo.set('dataJob',group+':'+next.id)
      const label=group==='reports'?'运行 EDA':group==='files'?'获取及核验文件':
        action==='viewer'?'查询 Dataset Viewer':'查询文件清单'
      trackTask({id:next.id,kind:'data',action:label,target:owner,href:location.pathname+'?'+returnTo,
        record:path+'/'+group+'/'+next.id})
      // 接纳回执可能晚于版本切换。任务中心仍可定位原任务，当前阶段不被旧回执带回。
      if(!mounted.current) return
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
  const fixedTarget=scope.id?history.targets[0]:undefined
  const actions=<>
    {scope.field==='snapshot'&&fixedTarget&&<p className="hint">固定快照 {scope.id} · 平台记录 {fixedTarget.id}
      {' · DOI '}{fixedTarget.doi||'未登记'}{' · 版本标签 '}{fixedTarget.versionLabel||'未登记'}</p>}
    {scope.field==='observation'&&scope.id&&<p className="hint">{fixedTarget?'文件清单将绑定当前观察的仓库提交。':
      '此仓库观察没有可核实的提交，仍可查看该资源已登记的文件和报告。'}</p>}
    {!scope.id&&!history.targets.length&&<p className="hint">当前资源暂无可查询的文件清单。</p>}
    <div className="actions">
      {history.targets.map((source, i) => <button key={source.platform + source.id} disabled={disabled}
        onClick={() => run('manifest/'+i+scope.segment)}>{source.platform==='DataCite'&&scope.id?'核对 DataCite DOI':
          '查询 '+source.platform+' 文件清单'} · {source.path || source.id}</button>)}
      {!scope.id&&history.targets.some(source => source.platform === 'Hugging Face') &&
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
  </>
  return <>
    <p className="data-version-status">{versionStates[history.analysisVersion]}</p>
    {!enabled && <p>工作台当前以只读模式运行。</p>}
    {selected?<details className="dataset-actions"><summary>查询清单或导入其他资料</summary>{actions}</details>:actions}
    {(working || job.data?.failure || recorded.isPending && checkRecord) &&
      <Operation action={actionLabels[action] ?? '数据分析'} stage={job.data?.failure ? '执行失败' : '正在处理'}
        active={working} id={jobId} elapsed={job.data?.elapsedMillis}>
        {job.data?.failure && <p role="alert">{job.data.failure}</p>}
        {busy && !jobId && <p>有其他资源正在处理，请等待该任务完成。</p>}
      </Operation>}
    {start.isError && <Problem error={start.error}/>}
    {job.isError && !lostJob && <Problem error={job.error}/>}
    {recorded.isError && <Problem error={recorded.error}/>}
    {detail.isPending && selected && <p role="status">正在读取已登记证据…</p>}
    {detail.isError && <Problem error={detail.error}/>}
    {detail.data&&report&&history.reportVersions[report]==='OTHER'&&<p className="notice">正在查阅其他版本的分析报告。</p>}
    {detail.data&&report&&history.reportVersions[report]==='UNKNOWN'&&<p className="notice">正在查阅分析报告，文件的版本归属无法确认。</p>}
    {detail.data && selected && <DataDetail key={selected.id} selected={selected} payload={detail.data}
      path={path} disabled={disabled} run={run} options={imports.data ?? []}/>}
    <details className="data-history" open={selected?undefined:true}><summary>数据分析历史</summary>
    <div className="actions">
      {(['inspections', 'files', 'reports'] as const).flatMap(section =>
        history[section].map(row => <button key={row.id} aria-pressed={selected?.id === row.id}
          onClick={() => setSelection({section, id: row.id})}>
          {row.kind === 'manifest' ? '文件清单' : row.kind === 'viewer' ? 'Viewer' : row.kind === 'file' ? '登记文件' :
            statusLabels[row.status ?? ''] ?? '分析报告'} · {time(row.at)}
          {section==='reports'&&row.id in history.reportVersions&&' · '+versionStates[history.reportVersions[row.id]!]}
        </button>))}
    </div>
    {(page > 0 || [history.inspections, history.files, history.reports].some(rows => rows.length === 10)) && <div className="actions">
      <button disabled={!page} onClick={() => setPage(page - 1)}>上一页历史</button>
      <button disabled={history.inspections.length < 10 && history.files.length < 10 && history.reports.length < 10}
        onClick={() => setPage(page + 1)}>下一页历史</button>
    </div>}
    </details>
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
function DataDetail({selected, payload, path, disabled, run, options}: {
  selected: Selection, payload: Record<string,unknown>, path: string,
  disabled: boolean, run: (action: string) => void, options: ReturnType<typeof importOptions>
}) {
  const [params]=useSearchParams()
  const next=new URLSearchParams(params);next.set('step','value');next.set('evidence','d'+selected.id)
  for(const field of ['report','evidenceKeys','evidenceVersion']) next.delete(field)
  try {
    if (selected.section === 'reports') return <>
      <Profile payload={payload} url={'/api/v1/' + path + '/reports/' + selected.id} id={selected.id} next={next}/>
    </>
    if (selected.section === 'files') {
      const stored = file(payload)
      const f = stored.data
      return <section><h3>{f.name}</h3>
        <p>{f.format.toUpperCase()} · {f.bytes.toLocaleString()} 字节 · {f.acquisition === 'official' ? '官方获取' : '手工导入'} · {time(stored.at)}</p>
        <p>版本 {shortFingerprint(f.revision) || '待核对'} · 许可证 {f.license || '未报告'} · 原始标识 {f.original}</p>
        <details><summary>完整版本与文件校验详情</summary><p>{f.revision} · <code>{f.sha256}</code> · {f.verification}</p></details>
        <KnowledgeActions kind="DATA_FILE" identity={selected.id} label="数据文件版本"/>
        <button className="primary-action" disabled={disabled} onClick={() => run('analyze/' + selected.id)}>启动 EDA</button>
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
  const registryOnly=data.target.platform==='DataCite'
  // 筛选仅改变显示位置，下载和绑定继续发送原始清单序号。
  const matches = data.files.map((row, index) => ({ row, index })).filter(({row}) =>
    (!dataOnly || !!row.format) && row.path.toLocaleLowerCase().includes(filter.trim().toLocaleLowerCase()))
  return <section>
    <h3>{registryOnly?'DataCite DOI 核对':data.target.platform+' 文件清单'}</h3>
    {data.target.snapshot&&<p>固定快照 {data.target.snapshot} · {data.target.doi||data.target.id} · 版本标签 {data.target.versionLabel||'未登记'}</p>}
    <p>获取时间 {time(data.fetchedAt)}{!registryOnly&&
      <> · 许可证 {data.license||'未报告'} · {data.files.length} 个条目{data.revision&&' · '+shortFingerprint(data.revision)}</>}</p>
    {data.revision&&<details><summary>完整清单版本</summary><code>{data.revision}</code></details>}
    {data.limits.map(line => <p key={line}>{line}</p>)}
    {data.files.length>0&&<>
    <div className="actions">
      <label>查找文件 <input type="search" value={filter} placeholder="路径或文件名"
        onChange={event => { setFilter(event.target.value); setPage(0) }}/></label>
      <label className="inline-check"><input type="checkbox" checked={dataOnly}
        onChange={event => { setDataOnly(event.target.checked); setPage(0) }}/> 仅可分析格式</label>
      <span className="hint">{matches.length} 个匹配</span>
    </div>
    {!matches.length && <p className="notice">没有匹配的文件。可缩短关键词或清除格式筛选。</p>}
    <div className="overflow-auto"><table><thead><tr><th>文件</th><th>类型</th><th>字节</th><th>平台校验</th><th>操作</th></tr></thead>
      <tbody>{matches.slice(page * 25, (page + 1) * 25).map(({row, index}) => {
        const fixedHub = hubFile(data, row)
        return <tr key={row.path}><td>{row.path}</td><td>{row.type}{row.format && ' · ' + row.format}</td><td>{row.bytes ?? '未提供'}</td>
          <td>{row.checksum||row.objectSha?<details><summary>{shortFingerprint(row.checksum||row.objectSha)}</summary>
            <code>{row.checksum||row.objectSha}</code></details>:'未提供'}</td><td>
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
    </>}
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

/** 从报告读取实际数据范围，字段、分布及样本分别展示。 */
function Profile({payload,url,id,next}: {payload:Record<string,unknown>,url:string,id:string,next:URLSearchParams}) {
  const analyzed=object(payload.analysis), input=file(payload.file)
  const columns=Array.isArray(analyzed.columns)?analyzed.columns.map(object):[]
  const rows=Array.isArray(analyzed.preview)?analyzed.preview:[]
  const [tab,setTab]=useState('fields'),[field,setField]=useState('')
  const succeeded=!analyzed.error&&['complete','limited'].includes(str(analyzed.status))
  const distributions=columns.filter(column=>column.numeric||column.list||column.groupSizeCounts)
  const current=distributions.find(column=>column.name===field)??distributions[0]
  return <article className="eda-report">
    <header className="document-header"><small>探索性数据分析 · {statusLabels[str(analyzed.status)]}</small>
      <h3>{input.data.name}</h3><p>{succeeded?str(analyzed.scope):'这次分析未生成可用统计。'}</p>
      <p className="report-revision">文件修订 {shortFingerprint(input.data.revision)||'未绑定平台版本'}</p>
      {succeeded&&<div className="metric-row">{[['读取行',analyzed.rows],['解析字段',analyzed.columnCount],['重复行',analyzed.duplicateRows]].map(([label,value])=>
        <div key={String(label)}><span>{String(label)}</span><strong>{metric(value)}</strong></div>)}</div>}
      <div className="actions">{succeeded&&<Link className="button primary-action" to={'?'+next}>将此报告用于科研评价</Link>}
        <a href={url+'?format=markdown'} download="data-analysis.md">导出 Markdown</a></div>
    </header>
    {!!analyzed.error&&<p className="notice error" role="alert">{String(analyzed.error)}。请核对原文件与格式后重新发起。</p>}
    {succeeded&&<><nav className="report-tabs" aria-label="EDA 报告内容">
      {([['fields','字段与缺失值'],['distributions','分布与分组'],['sample','已读样本']] as const).map(([key,title])=>
        <button key={key} aria-pressed={tab===key} onClick={()=>setTab(key)}>{title}</button>)}
    </nav>
    {tab==='fields'&&<div className="data-table"><table>
      <thead><tr><th scope="col">字段</th><th scope="col">类型</th><th scope="col">不同值</th><th scope="col">缺失值</th></tr></thead>
      <tbody>{columns.map((column,i)=><tr key={i}><th scope="row">{str(column.name)}
        {column.researchFieldHint===true&&<small>分组标识线索</small>}</th>
        <td>{str(column.type)}</td><td>{metric(column.distinct)}</td>
        <td><div className="missing-value"><span>{metric(column.nulls)}</span>
          {typeof column.nullRatio==='number'&&<><meter min={0} max={1} value={column.nullRatio} aria-label={str(column.name)+' 缺失率'}/>
            <small>{(column.nullRatio*100).toFixed(2)}%</small></>}</div></td></tr>)}</tbody>
    </table></div>}
    {tab==='distributions'&&(current?<section className="report-section"><label>统计字段 <select value={str(current.name)} onChange={e=>setField(e.currentTarget.value??'')}>
      {distributions.map(column=><option key={str(column.name)}>{str(column.name)}</option>)}
      </select></label><ColumnStatistics column={current}/></section>:<p className="hint">此报告没有记录数值分位或分组分布。</p>)}
    {tab==='sample'&&<section className="report-section"><p>前 {rows.length} 行预览（每格至多 160 字符）。</p>
      <div className="data-table"><table><thead><tr>{columns.map((col,i)=><th key={i}>{str(col.name)}</th>)}</tr></thead>
        <tbody>{rows.map((row,i)=><tr key={i}>{list(nullable(str))(row).map((value,j)=>
          <td key={j}>{value===null?<i>Null</i>:value===''?<i>空字符串</i>:value}</td>)}</tr>)}</tbody>
      </table></div></section>}
    </>}
    <KnowledgeActions kind="EDA" identity={id} label="EDA 报告"/>
    <details className="report-technology"><summary>数据版本、分析口径与技术详情</summary>
      <p>{input.data.revision||'版本待核对'} · SHA-256 <code>{input.data.sha256}</code></p><p>{String(analyzed.method)}</p>
      <a href={url} download="data-analysis.json">导出原始 JSON</a>
    </details>
  </article>
}

/** 缺失统计保留未知状态，分位数和频数来自已保存报告。 */
function metric(value:unknown) {
  return typeof value==='number'&&Number.isFinite(value)?value.toLocaleString(undefined,{maximumFractionDigits:6})
    : typeof value==='string'&&value?value:'未计算'
}
function ColumnStatistics({column}:{column:Record<string,unknown>}) {
  const numeric=column.numeric&&typeof column.numeric==='object'?object(column.numeric):{}
  const arrays=column.list&&typeof column.list==='object'?object(column.list):{}
  const measures=[['均值',numeric.mean],['总体标准差',numeric.populationStddev],['数组元素总数',arrays.elements],['空数组',arrays.empty]] as const
  return <><dl className="column-statistics">{measures.filter(([,value])=>value!==undefined).map(([label,value])=>
    <div key={label}><dt>{label}</dt><dd>{metric(value)}</dd></div>)}</dl>
    <Distribution label="数组长度分布" unit="行" counts={arrays.lengthCounts}/>
    <Distribution label="每组行数分布" unit="组" counts={column.groupSizeCounts}/>
    <Quantiles numeric={numeric}/>
    <details><summary>核对列统计原文</summary><pre className="whitespace-pre-wrap">{JSON.stringify(column,null,2)}</pre></details>
  </>
}

/** 每条标记表示分位数在已读最值范围内的位置。退化或非有限范围照常保留实际数值。 */
function Quantiles({numeric}:{numeric:Record<string,unknown>}) {
  if(!Object.hasOwn(numeric,'median')) return null
  const min=numeric.min==null?NaN:Number(numeric.min),max=numeric.max==null?NaN:Number(numeric.max)
  const span=max-min
  const points=[['最小值',numeric.min],['25% 分位',numeric.q25],['中位数',numeric.median],
    ['75% 分位',numeric.q75],['最大值',numeric.max]] as const
  return <figure className="distribution quantiles"><figcaption>数值分位 · 已读范围
    <small>有效数值 {metric(numeric.finite)} 个 · 横轴表示最小值到最大值的位置</small></figcaption>
    <div className="distribution-axis"><span></span><span>{metric(numeric.min)} — {metric(numeric.max)}</span><span>实际值</span></div>
    {points.map(([name,value])=>{
      const position=(Number(value)-min)/span
      return <div key={name}><span>{name}</span>
        {value!=null&&Number.isFinite(position)&&position>=0&&position<=1
          ? <meter min={0} max={1} value={position} aria-label={name+' '+metric(value)}/>:<span/>}
        <strong>{metric(value)}</strong></div>
    })}
  </figure>
}

/** 横条按同一最大频数缩放。区间和数量直接来自报告。 */
function Distribution({label,unit,counts}:{label:string,unit:string,counts:unknown}) {
  if(!counts||typeof counts!=='object'||Array.isArray(counts)) return null
  const bins=Object.entries(counts).filter((item):item is [string,number]=>
    /^[0-9]+\+?$/.test(item[0])&&typeof item[1]==='number'&&Number.isFinite(item[1])&&item[1]>=0)
  if(!bins.length) return null
  const max=Math.max(1,...bins.map(([,frequency])=>frequency))
  return <figure className="distribution"><figcaption>{label}<small>横轴为频数，范围 0 – {metric(max)}{unit}</small></figcaption>
    <div className="distribution-axis"><span>分组</span><span>0 — {metric(max)}</span><span>频数</span></div>
    {bins.map(([bin,frequency])=><div key={bin}><span>{bin}</span>
      <meter min={0} max={max} value={frequency} aria-label={bin+' · '+frequency+unit}/><strong>{metric(frequency)} {unit}</strong></div>)}
  </figure>
}
