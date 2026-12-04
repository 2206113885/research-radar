// 模型页仅由显式按钮打开系统浏览器、加载当前服务商目录及测试推理。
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
    if(path.startsWith('test/')) await request('ai/'+path,aiTask,{method:'POST',status:202})
    else client.setQueryData(['ai'],await request('ai/'+path,settings,{method:'POST'}))
  },onSettled:()=>ai.refetch()})
  return <><Heading title="AI 模型"/><Result query={ai}>{({session:s,enabled,models,catalog,task,service,services})=>{
    const disabled=!enabled || action.isPending || s.waiting || !!task?.active
    const member=service.id==='CHATGPT'
    const local=service.localTimeout!==null
    const selected=models.find(m=>m.slug===s.selection)
    return <><section className="panel padded ai-panel"><label>服务商 <select aria-label="服务商" value={service.id}
      disabled={disabled} onChange={e=>action.mutate('provider/'+e.target.value)}>
      {services.map(p=><option key={p.id} value={p.id}>{p.label} · {p.auth}</option>)}</select></label>
      <p>用量来源 · {service.billing}</p></section>
      {member?<section className="panel padded ai-panel"><h2>ChatGPT 会员授权</h2>
      <p role="status">{s.waiting?'等待浏览器授权':s.connected?'已连接':'未连接'} · {s.permitted?'已获会员推理权限':'尚未获得会员推理权限'}</p>
      {s.account && <p>账户与工作区连接编号 · {s.account}</p>}{s.notice && <p>{s.notice}</p>}{!enabled && <p>本机写入开关已关闭。</p>}
      <div className="actions"><button className="plan-login" disabled={disabled} onClick={()=>action.mutate('login')}><img src={symbol} alt="" width="28" height="28"/>Continue with ChatGPT</button>
      {s.connected && <button disabled={action.isPending || !enabled || task?.active} onClick={()=>action.mutate('logout')}>退出登录</button>}
      {s.registered && <button disabled={disabled} onClick={()=>{if(confirm('解除本地注册并清除凭据？'))action.mutate('disconnect')}}>解除本地连接</button>}</div>
      {s.registered && <p>登录将重新授权已登记的工作区。更换账户或工作区时先解除本地连接。</p>}</section>:local?<section className="panel padded ai-panel"><h2>{service.label} 推理服务</h2>
      <p>连接目标 · {service.recipient} · {service.protocol}</p>
      <p role="status">{s.connected?'最近目录检查已连接':'服务尚未验证'} · {s.notice}</p>
      <p>后端地址变量 <code>{service.id==='OLLAMA'?'RADAR_OLLAMA_BASE_URL':'RADAR_VLLM_BASE_URL'}</code>，更改后重启工作台。</p>
      <p>{service.id==='OLLAMA'?'无需密钥。真实本地运行前，请核对 Ollama 已关闭云功能并选用本机权重。':
        '可选密钥 RADAR_VLLM_API_KEY · '+(s.configured?'已配置':'未配置')}</p>
      <p>本地执行使用服务端计算资源。回环地址也可连接隧道或转发服务，执行位置由服务端决定。</p>
      {!enabled && <p>本机写入开关已关闭。</p>}</section>:<section className="panel padded ai-panel"><h2>{service.label} 密钥配置</h2>
      <p role="status">{s.configured?'已配置':'未配置'} · {s.connected?'目录认证通过':'目录尚未验证'}</p>
      <p>在启动 Web JAR 的后端环境中设置 <code>{service.variable}</code>，重启后获取目录。</p>
      {s.notice && <p>{s.notice}</p>}{!enabled && <p>本机写入开关已关闭。</p>}</section>}
      <section className="panel padded ai-panel"><h2>可用模型</h2>
      <p>当前选择 · {s.selection || '尚未选择模型'}</p>
      <button disabled={disabled || (member?!s.permitted:!local && !s.configured)} onClick={()=>action.mutate(member?'catalog':'catalog/'+service.id)}>获取账户模型目录</button>
      {!!models.length && <label>模型 <select aria-label="模型" disabled={disabled} value={models.findIndex(m=>m.slug===s.selection)}
        onChange={e=>action.mutate('select/'+catalog+'/'+e.target.value)}><option value="-1" disabled>选择模型</option>
        {models.map((m,i)=><option key={m.slug} value={i}>{m.name} · {m.slug}</option>)}</select></label>}
      {selected && !member && !local && <p>目录报告的上下文窗口 {selected.contextWindow ?? '未知'} · 模型最大输出 {selected.maxOutputTokens ?? '未知'} tokens。
        文本 Responses 支持可通过连接测试核验。</p>}
      <button disabled={disabled || !s.permitted || !s.selection} onClick={()=>{
        if(confirm(s.account+'，'+service.label+' / '+s.selection+'。向 '+service.recipient+' 发送一次只要求回复 OK 的连接测试，使用'+service.billing+'？')) action.mutate('test/'+s.choice)
      }}>测试连接</button>{task?.baseId==='' && task.provider===service.label && <><p role="status">{task.state}</p>
        {!task.active && <p>请求模型 {task.requestedModel} · 推理请求 {task.requests} 次 · 任务耗时 {(task.elapsedMillis/1000).toFixed(3)} 秒 · 终止事件 {task.terminalEvent ?? '未收到'}
          <br/>响应模型 {task.actualModel ?? '未知'} · Token 用量 {Object.keys(task.usage).length?JSON.stringify(task.usage):'未知'}</p>}</>}</section>
      <section className="panel padded ai-panel"><h2>用量与预算</h2><p>{service.billing}。{local?'本地执行不使用 ChatGPT 套餐或云端 API 额度。':'剩余用量未知。'}{service.id==='OPENAI' && '可包含已领取且实际可用的 Pro API credits。'}</p>
        <p>请求上限 {service.inputBytes.toLocaleString()} 字节 · 响应上限 {service.responseBytes.toLocaleString()} 字节
          {service.outputTokens && ' · 单次输出最多 '+Math.min(service.outputTokens,selected?.maxOutputTokens ?? service.outputTokens,selected?.contextWindow ?? service.outputTokens).toLocaleString()+' tokens'}</p>
        {local && <p>服务实际窗口 {service.runtimeWindow ?? '未知'} tokens · 模型理论上限未知。
          当前指令与输入合计最多 {service.textBytes?.toLocaleString()} UTF-8 字节，单次等待 {service.localTimeout} 秒。
          实际输入和输出 Token 以服务返回的用量为准。</p>}
        {member && <External url={usageUrl} label="管理 ChatGPT 用量"/>}</section>
      {member && s.permitted && !welcomed && <dialog open aria-label="会员授权已生效"><h2>正在使用你的 ChatGPT 套餐</h2>
        <p>已确认的推理请求将使用你的套餐。你可以在 ChatGPT 设置中管理用量。</p>
        <button onClick={()=>{localStorage.setItem('radar-plan-welcome','1');setWelcomed(true)}}>知道了</button></dialog>}
    </>
  }}</Result>{action.isError && <Problem error={action.error}/>}</>
}
