// 统一资源入口。一次检索通过现有分页接口读取各平台小批摘要，不合并不同的资源身份。
import { Link, useSearchParams } from 'react-router'
import { useRead } from '../api/queries'
import { list, num, shape, str } from '../api/decode'
import { Heading, Result } from '../components/Common'

const datasetPage = shape({ total:num, items:list(shape({id:num,latestTitle:str})) })
const paperPage = shape({ total:num, items:list(shape({paper:shape({baseId:str,version:num,title:str})})) })
// 列表摘要直接包含仓库路径。仅详情响应才使用 latest 观察对象。
const repoPage = shape({ total:num, items:list(shape({id:num,source:str,path:str})) })

/** 保留用户输入的查询，并将原始书目、候选号和仓库号直接交给对应详情。 */
export function Library() {
  const [params, setParams] = useSearchParams()
  const q = params.get('q') ?? ''
  const query = new URLSearchParams({q,size:'4'})
  const browse = q ? '?' + new URLSearchParams({q}) : ''
  const datasets = useRead('candidates?' + query, datasetPage)
  const papers = useRead('papers?' + query, paperPage)
  const repos = useRead('resources?' + query, repoPage)
  return <>
    <Heading title="科研资源库"/>
    <form className="library-search" key={q} onSubmit={event=>{
      event.preventDefault()
      const term = String(new FormData(event.currentTarget).get('term') ?? '').trim()
      setParams(term?{q:term}:{})
    }}>
      <label htmlFor="library-term">查找研究资料</label>
      <div className="actions">
        <input id="library-term" name="term" type="search" defaultValue={q} maxLength={160} placeholder="题名、DOI、arXiv 编号或仓库名称"/>
        <button>搜索资源库</button>
      </div>
    </form>
    <div className="library-grid">
      <section className="library-shelf"><header><h2>数据集</h2><span>Zenodo · DataCite</span></header>
        <Result query={datasets}>{data=><><p>{data.total.toLocaleString()} 个{q?'匹配':'已发现'}数据集</p>
          <ul>{data.items.map(item=><li key={item.id}><Link to={'/candidates/'+item.id+browse}>{item.latestTitle}</Link></li>)}</ul>
          {!data.items.length && <p>当前没有可显示的数据集。</p>}</>}</Result>
        <Link to={'/candidates'+browse}>浏览数据集 →</Link>
      </section>
      <section className="library-shelf"><header><h2>论文</h2><span>arXiv</span></header>
        <Result query={papers}>{data=><><p>{data.total.toLocaleString()} 篇{q?'匹配':'已发现'}论文</p>
          <ul>{data.items.map(({paper})=><li key={paper.baseId}>
            <Link to={'/papers/'+paper.baseId.replace('/','~')+'/'+paper.version+browse}>{paper.title}</Link>
            <small>arXiv:{paper.baseId}v{paper.version}</small>
          </li>)}</ul>
          {!data.items.length && <p>当前没有可显示的论文。</p>}</>}</Result>
        <Link to={'/papers'+browse}>浏览论文版本 →</Link>
      </section>
      <section className="library-shelf"><header><h2>代码与数据仓库</h2><span>GitHub · Hugging Face</span></header>
        <Result query={repos}>{data=><><p>{data.total.toLocaleString()} 个{q?'匹配':'已发现'}仓库</p>
          <ul>{data.items.map(item=><li key={item.id}><Link to={'/resources/'+item.id+browse}>{item.path}</Link>
            <small>{item.source==='HF_DATASET'?'Hugging Face':'GitHub'}</small>
          </li>)}</ul>
          {!data.items.length && <p>当前没有可显示的仓库。</p>}</>}</Result>
        <Link to={'/resources'+browse}>浏览仓库 →</Link>
      </section>
    </div>
  </>
}
