// 详情页的本地操作。组件只传资料身份，不接触模型、平台或文件下载。
import { useState } from 'react'
import { Link } from 'react-router'
import { useQuery } from '@tanstack/react-query'
import { cell, useKnowledgeEdit, useKnowledgeList } from '../api/knowledge'
import { bool, nullable, shape, str } from '../api/decode'
import { ApiError, request } from '../api/client'
import { Problem } from './Common'

const state = shape({enabled:bool,selected:bool,id:nullable(str)})

/** 收藏与项目成员各自保存。项目选择仅在用户打开时读取本地分页。 */
export function KnowledgeActions({kind, identity, label='资料'}: {kind:string, identity:string, label?:string}) {
  const [projects,setProjects]=useState(false), [page,setPage]=useState(0)
  const [added,setAdded]=useState<{id:string,title:string}|null>(null)
  const favorite=useQuery({queryKey:['knowledge','favorite',kind,identity],retry:false,
    queryFn:({signal})=>request('knowledge/favorite?'+new URLSearchParams({kind,key:identity}),state,{signal})})
  const catalog=useKnowledgeList('projects','page='+page,projects)
  const edit=useKnowledgeEdit()
  const create=useKnowledgeEdit()
  // 旧模型继续可读。个人科研页会说明所需数据库版本。
  if (favorite.error instanceof ApiError && favorite.error.code==='KNOWLEDGE_SCHEMA_NOT_READY') return null
  if (!favorite.data) return favorite.isError ? <Problem error={favorite.error}/> : null
  const {enabled,selected,id}=favorite.data
  const linkProject=(project:string,title:string)=>edit.mutate({action:'project-link',id:project,kind,key:identity,value:true},
    {onSuccess:()=>setAdded({id:project,title})})
  return <div className="knowledge-actions">
    <button type="button" disabled={!enabled || edit.isPending}
      onClick={()=>edit.mutate({action:'favorite',kind,key:identity,value:!selected})}>
      {selected?'取消收藏':'收藏'}{label}
    </button>
    <button type="button" disabled={!enabled} aria-expanded={projects} onClick={()=>setProjects(!projects)}>加入项目</button>
    {id && selected && <Link to={'/my-research?tab=favorites&id='+id}>收藏详情</Link>}
    {!enabled && <small>当前以只读方式运行。</small>}
    {edit.isError && <Problem error={edit.error}/>}
    {projects && <div className="knowledge-pick">
      {catalog.isError && <Problem error={catalog.error}/>}
      {catalog.data?.items.map(project=><button type="button" key={cell(project,'id')} disabled={edit.isPending}
        onClick={()=>linkProject(cell(project,'id'),cell(project,'title'))}>{cell(project,'title')}</button>)}
      {catalog.data && <details>
        <summary>新建项目并加入此资料</summary>
        <form className="knowledge-form" onSubmit={event=>{
          event.preventDefault()
          const title=String(new FormData(event.currentTarget).get('title')??'').trim()
          if (title) create.mutate({action:'project',id:'',title,goal:'',status:'待探索'},
            {onSuccess:data=>linkProject(data.id,title)})
        }}>
          <label>新项目名称<input name="title" maxLength={160} required/></label>
          <button disabled={create.isPending||edit.isPending}>创建并加入</button>
        </form>
        {create.isError && <Problem error={create.error}/>}
        {create.isSuccess && edit.isError && <Link to={'/my-research?tab=projects&id='+create.data.id}>打开已创建项目</Link>}
      </details>}
      {page>0 && <button type="button" onClick={()=>setPage(page-1)}>上一组项目</button>}
      {catalog.data?.hasNext && <button type="button" onClick={()=>setPage(page+1)}>下一组项目</button>}
      {added && <p role="status">已加入 <Link to={'/my-research?tab=projects&id='+added.id}>{added.title}</Link></p>}
    </div>}
  </div>
}

/** 评价 UUID 和数组位置构成选题身份，用户无需重新输入模型标题。 */
export function SaveOpportunity({evaluation,position}:{evaluation:string,position:number}) {
  const [saved,setSaved]=useState('')
  const edit=useKnowledgeEdit(setSaved)
  return <div className="knowledge-actions">
    {saved ? <Link to={'/my-research?tab=opportunities&id='+saved}>查看已保存研究机会</Link>
      : <button type="button" disabled={edit.isPending} onClick={()=>edit.mutate({action:'save-opportunity',evaluation,position})}>保存研究机会</button>}
    {edit.isError && <Problem error={edit.error}/>}
  </div>
}
