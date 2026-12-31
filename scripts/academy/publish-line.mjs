// Opt-in only. Local teaching server, fixed fixture IDs, never replace an existing document.
import {readFileSync} from 'node:fs'
import {join} from 'node:path'
import {root} from './runtime.mjs'
const load = name => readFileSync(join(root,name),'utf8')
const corpus = JSON.parse(load('evaluation/academy59/lines.json'))
const secret = load('.m2/local/lab.users').match(/^curator=([a-f0-9]{64})$/m)?.[1]
if (!secret || process.argv[2]!=='--course') throw Error('仅用于本机课程库，请检查课程账号和 --course 参数')
const headers = {'Content-Type':'application/json','X-User-Id':'curator',Authorization:'Bearer '+secret}
async function send(path, doc) {
  return fetch('http://127.0.0.1:18080/api/v1/'+path, {
    method:doc?'POST':'GET',body:JSON.stringify(doc),headers,redirect:'error',signal:AbortSignal.timeout(60000)
  })
}
for (const {doc, name, facts} of corpus) {
  if (!/^line59-00[123]$/.test(doc)) throw Error('不在课程范围内')
  const old = await send('documents/'+doc)
  if (old.ok) {
    console.log(doc,'已存在，跳过，请人工复核版本和正文')
    continue
  }
  if (old.status!==404) throw Error(doc+' 读取失败 '+old.status)
  const content = '# '+name+'\n\n'+facts.map(([key,value])=>'## '+key+'\n\n【'+name+'】'+key+'：'+value+'。').join('\n\n')
  const res = await send('knowledge-bases/course/documents',{documentId:doc,filename:doc+'.md',version:1,dimensions:{},content})
  if (!res.ok || (await res.json()).chunkCount!==4) throw Error(doc+' 写入异常 '+res.status)
  console.log(doc, '已发布 4 段')
}
