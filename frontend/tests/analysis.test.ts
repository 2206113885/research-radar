// 从服务端报告的运行时解码到 Markdown 导出，核对部分正文、历史身份、用量与引文边界。
import { describe, expect, it } from 'vitest'
import { coverage, evidenceSummary, markdown, report } from '../src/api/analysis'
const saved={
  entry:{id:'synthetic',provider:'ChatGPT',baseId:'cs/9900001',version:1,mode:'full',started:'2026-12-01T00:00:00Z',
    ended:'2026-12-01T00:00:08Z',state:'分析成功',model:'returned',requestedModel:'selected',actualModel:'returned'},
  provider:'ChatGPT',template:'research-report-1',hash:'input-hash',pdf:'pdf-hash',parser:'Synthetic Parser',
  first:2,last:3,total:4,usage:{},input:'synthetic input',
  claims:[{section:'实验方法',kind:'AI解释',statement:'模拟解释',page:2,quote:'<img src=x>',verification:'引文未核实'}]
}
describe('保存的论文报告',()=>{
  it('导出选择的工作模型和响应实际模型，未知用量仍可辨认',()=>{
    const result=markdown(report(saved))
    for(const text of ['cs/9900001v1','selected','returned','部分正文 · 物理页 2–3 / 4','引文未核实','Token 用量 · 未知','    <img src=x>'])
      expect(result).toContain(text)
  })
  it('完整页范围和摘要使用不同覆盖说明',()=>{
    expect(coverage(report({...saved,first:1,last:4}))).toContain('完整正文')
    expect(coverage(report({...saved,entry:{...saved.entry,mode:'abstract'}}))).toContain('摘要')
  })
  it('仅在成功报告中分别计数作者事实、匹配、未核实引用与未知项',()=>{
    const claim=saved.claims[0]
    const claims=[claim,{...claim,kind:'作者事实',verification:'原文片段匹配'},{...claim,kind:'未知',verification:'未报告'}]
    const summary=evidenceSummary(report({...saved,claims}))
    expect(summary).toContain('作者事实 1 项，其中原文片段匹配 1 项')
    expect(summary).toContain('引文未核实 1 项，未知 1 项')
    expect(markdown(report({...saved,claims}))).toContain(summary)
    expect(evidenceSummary(report({...saved,entry:{...saved.entry,state:'结果待确认'}}))).toContain('尚无通过结构校验')
  })
  it.each(['OpenAI API','DeepSeek API','Ollama','vLLM'])('导出保留 %s 的计费身份和返回模型',provider=>{
    const metric=provider==='Ollama'?'eval_count':'output_tokens_details.reasoning_tokens'
    const decoded=report({...saved,provider,entry:{...saved.entry,provider},usage:{[metric]:7}})
    const text=markdown(decoded)
    expect(text).toContain('请求模型 · '+provider+' / selected')
    expect(text).toContain('响应报告的模型 · returned')
    expect(text).toContain(JSON.stringify({[metric]:7}))
  })
  it('错误的页码类型无法进入报告视图',()=>{
    expect(()=>report({...saved,claims:[{...saved.claims[0],page:'2'}]})).toThrow()
  })
})
