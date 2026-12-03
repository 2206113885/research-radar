// 模型页仅由显式按钮打开系统浏览器、加载目录及测试会员推理。
import symbol from '../assets/openai-symbol.svg?no-inline'
import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useAi, settings, aiTask } from '../api/analysis'
import { request } from '../api/client'
import { External, Heading, Problem, Result } from '../components/Common'
export const usageUrl='https://chatgpt.com/settings/usage'
/** 登录等待期间仅读取本机状态。第一次授权推理后提示实际使用的用量来源。 */
export function AiSettings() {
  const ai=useAi(),client=useQueryClient()
  const [welcomed,setWelcomed]=useState(()=>localStorage.getItem('radar-plan-welcome')==='1')
  const action=useMutation({retry:false,mutationFn:async(path:string)=>{
    if(path==='test') await request('ai/test/'+ai.data?.session.choice,aiTask,{method:'POST',status:202})
    else client.setQueryData(['ai'],await request('ai/'+path,settings,{method:'POST'}))
  },onSettled:()=>ai.refetch()})
  return <><Heading title="AI 模型"/><Result query={ai}>{({session:s,enabled,models,catalog,task})=>{
    const disabled=!enabled || action.isPending || s.waiting || !!task?.active
    return <><section className="panel padded ai-panel"><h2>ChatGPT 会员授权</h2>
      <p role="status">{s.waiting?'等待浏览器授权':s.connected?'已连接':'未连接'} · {s.permitted?'已获会员推理权限':'尚未获得会员推理权限'}</p>
      {s.account && <p>账户与工作区连接编号 · {s.account}</p>}{s.notice && <p>{s.notice}</p>}{!enabled && <p>本机写入开关已关闭。</p>}
      <div className="actions"><button className="plan-login" disabled={disabled} onClick={()=>action.mutate('login')}><img src={symbol} alt="" width="28" height="28"/>Continue with ChatGPT</button>
      {s.connected && <button disabled={action.isPending || !enabled || task?.active} onClick={()=>action.mutate('logout')}>退出登录</button>}
      {s.registered && <button disabled={disabled} onClick={()=>{if(confirm('解除本地注册并清除凭据？'))action.mutate('disconnect')}}>解除本地连接</button>}</div>
      {s.registered && <p>登录将重新授权已登记的工作区。更换账户或工作区时先解除本地连接。</p>}</section>
      <section className="panel padded ai-panel"><h2>可用模型</h2>
      <p>使用 ChatGPT 套餐 · {s.selection || '尚未选择模型'}</p>
      <button disabled={disabled || !s.permitted} onClick={()=>action.mutate('catalog')}>获取账户模型目录</button>
      {!!models.length && <label>模型 <select aria-label="模型" disabled={disabled} value={models.findIndex(m=>m.slug===s.selection)}
        onChange={e=>action.mutate('select/'+catalog+'/'+e.target.value)}><option value="-1" disabled>选择模型</option>
        {models.map((m,i)=><option key={m.slug} value={i}>{m.name} · {m.slug}</option>)}</select></label>}
      <button disabled={disabled || !s.permitted || !s.selection} onClick={()=>{
        if(confirm('账户 '+s.account+'，模型 '+s.selection+'。向 OpenAI 发送一次只要求回复 OK 的连接测试，使用此账户的 ChatGPT 套餐用量？')) action.mutate('test')
      }}>测试连接</button>{task?.baseId==='' && <><p role="status">{task.state}</p>
        {!task.active && <p>推理请求 {task.requests} 次 · 任务耗时 {(task.elapsedMillis/1000).toFixed(3)} 秒 · 终止事件 {task.terminalEvent ?? '未收到'}
          <br/>响应模型 {task.actualModel ?? '未知'} · Token 用量 {Object.keys(task.usage).length?JSON.stringify(task.usage):'未知'}</p>}</>}</section>
      <section className="panel padded ai-panel"><h2>会员用量</h2><p>剩余套餐用量未知。API Key 使用 API 组织额度，包括符合资格并已领取的 Pro API credits。</p>
        <External url={usageUrl} label="管理 ChatGPT 用量"/></section>
      {s.permitted && !welcomed && <dialog open aria-label="会员授权已生效"><h2>正在使用你的 ChatGPT 套餐</h2>
        <p>已确认的推理请求将使用你的套餐。你可以在 ChatGPT 设置中管理用量。</p>
        <button onClick={()=>{localStorage.setItem('radar-plan-welcome','1');setWelcomed(true)}}>知道了</button></dialog>}
    </>
  }}</Result>{action.isError && <Problem error={action.error}/>}</>
}
