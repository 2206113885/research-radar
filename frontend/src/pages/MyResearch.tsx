// 我的科研工作台。个人文本仅在编辑正文和无缓存的详情中传输。
import { useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router'
import { useQuery } from '@tanstack/react-query'
import Markdown from 'react-markdown'
import { request } from '../api/client'
import { cell, knowledgeChildren, useKnowledgeEdit, useKnowledgeList, uuid } from '../api/knowledge'
import { object } from '../api/decode'
import { Heading, Problem, Result, httpLink } from '../components/Common'

type Row=Record<string,unknown>
const tabs:Record<string,string>={ favorites:'收藏',projects:'科研项目',opportunities:'研究机会',notes:'笔记',tags:'标签' }
const types:Record<string,string>={ PAPER:'论文基础身份',PAPER_VERSION:'论文版本',CANDIDATE:'数据集',SNAPSHOT:'数据集快照',
  RESOURCE:'科研资源',OBSERVATION:'仓库观察',PAPER_ANALYSIS:'论文分析',DATA_FILE:'数据文件版本',EDA:'EDA 报告',EVALUATION:'科研评价' }
const platform:Record<string,string>={ ARXIV:'arXiv',ZENODO:'Zenodo',DATACITE:'DataCite',GITHUB_REPOSITORY:'GitHub',HF_DATASET:'Hugging Face' }
const statuses=['待评估','调研中','准备实验','研究中','暂缓','放弃','已完成']

/** 资料链接由后端按业务键构造，前端再次限定站内相对路径。 */
function RecordLink({row,title}:{row:Row,title?:string}) {
  const path=cell(row,'href'), label=title ?? cell(row,'title')
  return /^\/(?:candidates|resources|papers|research)(?:[/?]|$)/.test(path)
    ? <Link to={path}>{label}</Link> : <span>{label}</span>
}

/** 与简报阅读一致，原始 HTML 和媒体不会激活，链接只允许 HTTP 与 HTTPS。 */
function NoteMarkdown({text}:{text:string}) {
  return <Markdown skipHtml urlTransform={url=>httpLink(url)}
    components={{img:({alt})=><span>{alt}</span>,a:({href,children})=>href
      ? <a href={href} rel="noopener noreferrer" target="_blank">{children}</a> : <span>{children}</span>}}>{text}</Markdown>
}

function PageButtons({page,hasNext,go}:{page:number,hasNext:boolean,go:(n:number)=>void}) {
  return <div className="pager"><span>第 {page+1} 页</span>
    <button type="button" disabled={page===0} onClick={()=>go(page-1)}>上一页</button>
    <button type="button" disabled={!hasNext} onClick={()=>go(page+1)}>下一页</button></div>
}

function fields(event:FormEvent<HTMLFormElement>) {
  event.preventDefault()
  return Object.fromEntries(new FormData(event.currentTarget)) as Record<string,string>
}

/** 每个笔记可独立编辑与删除，已关联笔记编辑时保留明确的父对象。 */
function NoteEditor({row,scope,owner,enabled}:{row?:Row,scope:string,owner:string,enabled:boolean}) {
  const [editing,setEditing]=useState(!row), id=row?cell(row,'id'):''
  const [kind,setKind]=useState(row?cell(row,'kind'):'NOTE')
  const edit=useKnowledgeEdit(()=>{if (row) setEditing(false)})
  const parentType=row?['target','project','opportunity'].find(k=>cell(row,k)) ?? '':scope
  const parent=row&&parentType?cell(row,parentType):owner
  return <article className="knowledge-entry">
    {row && <><h3>{cell(row,'title')}</h3>
      {cell(row,'kind')==='TASK' && <p>{row.completed?'已完成':'待完成'}</p>}
      <NoteMarkdown text={cell(row,'body')}/>
      <button type="button" disabled={!enabled} onClick={()=>setEditing(!editing)}>{editing?'收起编辑':'编辑条目'}</button>
      <button type="button" disabled={!enabled || edit.isPending} onClick={()=>{
        if (confirm('删除这条个人记录？')) edit.mutate({action:'delete-note',id})
      }}>删除条目</button>
      {cell(row,'kind')==='TASK' && <button type="button" disabled={!enabled||edit.isPending} onClick={()=>edit.mutate({
        action:'note-status',id,completed:!row.completed
      })}>{row.completed?'标记待完成':'完成验证事项'}</button>}
    </>}
    {editing && <form className="knowledge-form" onSubmit={event=>{
      const form=event.currentTarget, data=fields(event)
      edit.mutate({action:'note',id,parentType,parent,kind,title:data.title,body:data.body,completed:kind==='TASK'&&!!row?.completed},
        {onSuccess:()=>{ if (!row) form.reset() }})
    }}>
      <label>记录类型<select aria-label="记录类型" value={kind} onChange={e=>setKind(e.target.value)}><option value="NOTE">笔记</option><option value="TASK">验证事项</option></select></label>
      <label>条目标题<input name="title" maxLength={160} defaultValue={row?cell(row,'title'):''} required/></label>
      <label>正文（支持 Markdown）<textarea name="body" maxLength={8000} defaultValue={row?cell(row,'body'):''}/></label>
      <button disabled={!enabled||edit.isPending}>{row?'保存条目':'添加条目'}</button>
    </form>}
    {edit.isError && <Problem error={edit.error}/>}
  </article>
}

/** 标签可以多选。定义和收藏关联使用独立的动作。 */
function TagLinks({row,enabled}:{row:Row,enabled:boolean}) {
  const [page,setPage]=useState(0)
  const query=useKnowledgeList('tags','page='+page)
  const edit=useKnowledgeEdit()
  const selected=Array.isArray(row.tags)?row.tags.map(object):[]
  return <details><summary>标签 {selected.map(t=>cell(t,'name')).join('、')}</summary>
    <Result query={query}>{data=><>
      {data.items.map(t=><label key={cell(t,'id')} className="knowledge-tag"><input type="checkbox"
        checked={selected.some(s=>cell(s,'id')===cell(t,'id'))} disabled={!enabled||edit.isPending}
        onChange={e=>edit.mutate({action:'tag-link',id:cell(row,'id'),tag:cell(t,'id'),value:e.target.checked})}/>
        {cell(t,'name')}</label>)}
      {!data.items.length&&<Link to="/my-research?tab=tags">创建标签</Link>}
      <PageButtons page={page} hasNext={data.hasNext} go={setPage}/>
    </>}</Result>
    {edit.isError && <Problem error={edit.error}/>}
  </details>
}

function TagEditor({row,enabled}:{row?:Row,enabled:boolean}) {
  const edit=useKnowledgeEdit()
  const id=row?cell(row,'id'):''
  return <form className="knowledge-form" onSubmit={event=>{
    const form=event.currentTarget, data=fields(event)
    edit.mutate({action:'tag',id,name:data.name},{onSuccess:()=>{if (!row) form.reset()}})
  }}>
    <label>{row?'标签名称':'新标签名称'}<input name="name" defaultValue={row?cell(row,'name'):''} maxLength={60} required/></label>
    <div className="actions"><button disabled={!enabled||edit.isPending}>{row?'重命名':'创建标签'}</button>
      {row && <button type="button" disabled={!enabled||edit.isPending} onClick={()=>{
        if (confirm('删除标签和该标签的关联？')) edit.mutate({action:'delete-tag',id})
      }}>删除标签</button>}</div>
    {edit.isError && <Problem error={edit.error}/>}
  </form>
}

function ProjectEditor({row,enabled,open,close}:{row?:Row,enabled:boolean,open:(id:string)=>void,close:()=>void}) {
  const edit=useKnowledgeEdit(row?undefined:open)
  return <form className="knowledge-form" onSubmit={event=>{
    const data=fields(event)
    edit.mutate({action:'project',id:row?cell(row,'id'):'',title:data.title,goal:data.goal,status:data.status})
  }}>
    <label>项目名称<input required maxLength={160} name="title" defaultValue={row?cell(row,'title'):''}/></label>
    <label>项目状态<input required maxLength={60} name="status" defaultValue={row?cell(row,'status'):'待探索'}/></label>
    <label>研究目标<textarea maxLength={8000} name="goal" defaultValue={row?cell(row,'goal'):''}/></label>
    <div className="actions"><button disabled={!enabled||edit.isPending}>{row?'保存项目':'创建项目'}</button>
      {row && <button type="button" disabled={!enabled||edit.isPending} onClick={()=>{
        if (confirm('删除项目集合并解除资料关联？')) edit.mutate({action:'delete-project',id:cell(row,'id')},{onSuccess:close})
      }}>删除项目</button>}</div>
    {edit.isError && <Problem error={edit.error}/>}
  </form>
}

function OpportunityEditor({item,enabled}:{item:Row,enabled:boolean}) {
  const edit=useKnowledgeEdit()
  return <form className="knowledge-form" onSubmit={event=>{
    const data=fields(event)
    edit.mutate({action:'opportunity',id:cell(item,'id'),title:data.title,status:data.status,judgment:data.judgment,plan:data.plan,reason:data.reason},
      {onSuccess:()=>{ const reason=event.target instanceof HTMLFormElement?event.target.elements.namedItem('reason'):null
        if (reason instanceof HTMLInputElement) reason.value='' }})
  }}>
    <label>个人研究标题<input name="title" maxLength={160} required defaultValue={cell(item,'title')}/></label>
    <label>研究状态<select aria-label="研究状态" name="status" defaultValue={cell(item,'status')}>{statuses.map(s=><option key={s}>{s}</option>)}</select></label>
    <label>状态变化原因<input name="reason" maxLength={1000}/></label>
    <label>个人判断与主要困难<textarea name="judgment" maxLength={8000} defaultValue={cell(item,'judgment')}/></label>
    <label>研究计划<textarea name="plan" maxLength={8000} defaultValue={cell(item,'plan')}/></label>
    <button disabled={!enabled||edit.isPending}>保存研究计划</button>
    {edit.isError && <Problem error={edit.error}/>}
  </form>
}

/** 详情分页读取子项，导出走独立的完整有界快照。 */
function Detail({area,id,enabled,open,close}:{area:string,id:string,enabled:boolean,open:(id:string)=>void,close:()=>void}) {
  const [page,setPage]=useState(0)
  const detail=useQuery({queryKey:['knowledge','detail',area,id,page],retry:false,
    queryFn:({signal})=>request('knowledge/'+area+'/'+id+'?page='+page,object,{signal})})
  const edit=useKnowledgeEdit()
  return <Result query={detail}>{data=>{
    const item=object(data.item), notes=knowledgeChildren(data.notes), original=data.original?object(data.original):null
    const targets=data.targets?knowledgeChildren(data.targets):null, changes=data.changes?knowledgeChildren(data.changes):null
    const scope=area==='projects'?'project':area==='favorites'?'target':'opportunity'
    const exportPath='/api/v1/knowledge/'+area+'/'+id+'/export?format='
    return <section className="panel knowledge-detail"><div className="section-head"><h2>{cell(item,'title')}</h2><button type="button" onClick={close}>返回列表</button></div>
      {area!=='favorites' && <div className="actions"><a download href={exportPath+'json'}>导出 JSON</a>
        <a download href={exportPath+'markdown'}>导出 Markdown</a></div>}
      {area==='projects' && <ProjectEditor row={item} enabled={enabled} open={open} close={close}/>}
      {area==='favorites' && <RecordLink row={item} title="打开原始资料"/>}
      {area==='opportunities' && <><OpportunityEditor item={item} enabled={enabled}/>
        {original && <p><RecordLink row={original} title="原始 AI 评价"/> · {cell(original,'originalTitle')} · {cell(item,'model')}
          {' · 选题 '+(Number(item.position)+1)} · SHA-256 <code>{cell(item,'evidence_hash')}</code></p>}
        {changes && <details><summary>状态变化</summary>{changes.items.map(change=><p key={String(change.id)}>
          {cell(change,'previous')} → {cell(change,'current')} · {cell(change,'reason')||'未填写原因'}</p>)}</details>}
      </>}
      {targets && <section><h3>关联资料</h3>{!targets.items.length && <p>可以从资料详情加入此项目。</p>}
        {targets.items.map(t=><div className="knowledge-entry project-reference" key={cell(t,'id')}>
          <div><RecordLink row={t} title={cell(t,'kind')==='EVALUATION'?'科研评价报告':undefined}/>
            <small>{types[cell(t,'kind')]}</small>
            <details><summary>证据身份</summary><code>{cell(t,'target_key')}</code>
              {cell(t,'kind')==='EVALUATION'&&<p>{cell(t,'title')}</p>}
            </details>
          </div>
          <button type="button" disabled={!enabled||edit.isPending} onClick={()=>edit.mutate({
            action:'project-link',id,kind:cell(t,'kind'),key:cell(t,'target_key'),value:false
          })}>移出项目</button>
        </div>)}</section>}
      {edit.isError && <Problem error={edit.error}/>}
      <section><h3>个人笔记与验证事项</h3>
        <NoteEditor scope={scope} owner={id} enabled={enabled}/>
        {notes.items.map(row=><NoteEditor key={cell(row,'id')} row={row} scope={scope} owner={id} enabled={enabled}/>)}
      </section>
      <PageButtons page={page} hasNext={notes.hasNext||!!targets?.hasNext||!!changes?.hasNext} go={setPage}/>
    </section>
  }}</Result>
}

export function MyResearch() {
  const [params,setParams]=useSearchParams()
  const current=params.get('tab')??'favorites', area=Object.hasOwn(tabs,current)?current:'favorites'
  const id=params.get('id')??'', page=Math.max(0,Number(params.get('page'))||0)
  const term=params.get('q')??'',kind=params.get('kind')??'',source=params.get('source')??'',tag=params.get('tag')??''
  const from=params.get('from')??'',through=params.get('through')??''
  const sort=params.get('sort')??'recent', filter=new URLSearchParams({page:String(page),sort})
  if (area==='favorites') for (const [k,v] of Object.entries({kind,source,tag,from,through})) { if (v) filter.set(k,v) }
  if (!['notes','tags'].includes(area) && term) filter.set('q',term)
  const query=useKnowledgeList(area,filter.toString())
  const [tagPage,setTagPage]=useState(0)
  const tags=useKnowledgeList('tags','page='+tagPage,area==='favorites')
  const edit=useKnowledgeEdit()
  const set=(key:string,value:string)=>{
    const next=new URLSearchParams(params)
    if (value) next.set(key,value); else next.delete(key)
    if (key!=='page' && key!=='id') next.delete('page')
    setParams(next)
  }
  const open=(value:string)=>set('id',value)
  const showDetail=uuid(id)&&['favorites','projects','opportunities'].includes(area)
  return <><Heading title="我的科研"/>
    <div className="actions" aria-label="我的科研分类">{Object.entries(tabs).map(([key,name])=><Link key={key}
      aria-current={area===key?'page':undefined} to={'?tab='+key}>{name}</Link>)}</div>
    <Result query={query}>{data=><>
      {!data.enabled&&<p className="notice">当前仅可查阅。编辑需开启本机写入开关。</p>}
      {showDetail ? <Detail key={id} area={area} id={id} enabled={data.enabled} open={open} close={()=>open('')}/>
        : <section className="panel"><h2>{tabs[area]}</h2>
          {area==='projects'&&<details><summary>新建科研项目</summary>
            <ProjectEditor enabled={data.enabled} open={open} close={()=>open('')}/></details>}
          {area==='tags'&&<TagEditor enabled={data.enabled}/>}
          {area==='notes'&&<NoteEditor scope="" owner="" enabled={data.enabled}/>}
          {!['tags','notes'].includes(area)&&<form className="knowledge-form" key={area+term} onSubmit={event=>set('q',(fields(event).query??'').trim())}>
            <label>关键词<input name="query" maxLength={160} defaultValue={term}/></label><button>搜索</button>
          </form>}
          {area==='favorites'&&<div className="knowledge-filters">
            <label>资料类型<select value={kind} onChange={e=>set('kind',e.target.value)}><option value="">全部类型</option>
              {Object.entries(types).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select></label>
            <label>来源<select value={source} onChange={e=>set('source',e.target.value)}><option value="">全部来源</option>
              {Object.entries(platform).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select></label>
            <label>收藏开始日期（UTC）<input type="date" value={from} onChange={e=>set('from',e.target.value)}/></label>
            <label>收藏结束日期（UTC）<input type="date" value={through} onChange={e=>set('through',e.target.value)}/></label>
            <label>标签筛选<select value={tag} onChange={e=>set('tag',e.target.value)}><option value="">全部标签</option>
              {tag && !tags.data?.items.some(t=>cell(t,'id')===tag) && <option value={tag}>已选标签</option>}
              {tags.data?.items.map(t=><option key={cell(t,'id')} value={cell(t,'id')}>{cell(t,'name')}</option>)}</select></label>
            {tagPage>0&&<button type="button" onClick={()=>setTagPage(tagPage-1)}>上一组标签</button>}
            {tags.data?.hasNext&&<button type="button" onClick={()=>setTagPage(tagPage+1)}>下一组标签</button>}
          </div>}
          {area!=='tags'&&<label>时间排序<select value={sort} onChange={e=>set('sort',e.target.value)}>
            <option value="recent">最近优先</option><option value="oldest">最早优先</option></select></label>}
          {!data.items.length&&<p>此页暂无记录。</p>}
          {data.items.map(row=>{
            const key=cell(row,'id')
            if (area==='notes') return <NoteEditor key={key} row={row} scope="" owner="" enabled={data.enabled}/>
            if (area==='tags') return <TagEditor key={key} row={row} enabled={data.enabled}/>
            return <article className="knowledge-entry" key={key}><h3><Link to={'?'+new URLSearchParams({...Object.fromEntries(params),tab:area,id:key})}>{cell(row,'title')}</Link></h3>
              {area==='favorites'?<><p>{types[cell(row,'kind')]} · {platform[cell(row,'source')]}
                {typeof row.latest_version==='number' && ' · 已观察最高版本 v'+row.latest_version} · {cell(row,'created_at')}</p>
                <RecordLink row={row} title="打开原始资料"/>{' '}
                <button disabled={!data.enabled||edit.isPending} onClick={()=>edit.mutate({
                  action:'favorite',kind:cell(row,'kind'),key:cell(row,'target_key'),value:false
                })}>取消收藏</button>
                <TagLinks row={row} enabled={data.enabled}/></>:<>
                <p>{cell(row,'status')}{area==='opportunities' && typeof row.pending==='number' && ' · 待验证 '+row.pending+' 项'}</p>
                {area==='opportunities' && cell(row,'judgment') && <p>{cell(row,'judgment')}</p>}
              </>}
            </article>
          })}
          {edit.isError && <Problem error={edit.error}/>}
          <PageButtons page={page} hasNext={data.hasNext} go={n=>set('page',String(n))}/>
        </section>}
    </>}</Result>
  </>
}
