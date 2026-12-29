// Isolated in-memory counterpart for the file API, reachable only on loopback.
// Never forwards an operation. The only paths it knows are synthetic test paths.
import { createServer } from 'node:http'
import { createHash } from 'node:crypto'
import { strict as assert } from 'node:assert'
import { pathToFileURL } from 'node:url'

const root = new Map()
const parts = new Map()
const base = 'http://127.0.0.1:39149'
const sha = data => createHash('sha256').update(data).digest('hex')
const split = path => path.slice(0,path.lastIndexOf('/')) || '/'
const name = path => path.slice(path.lastIndexOf('/')+1)
const valid = path => /^\/DATA(?:\/[^/\\]+)*$/.test(path) && !path.split('/').some(s=>s==='.'||s==='..')
export async function storage(req,res) {
  const reply = (code,data='')=>{
    res.writeHead(code,{'Content-Type':'application/json'})
    res.end(JSON.stringify({success:code,data}))
  }
  try {
    if (!req.headers.authorization || req.headers.origin) return reply(403)
    const url = new URL(req.url,base)
    assert.equal(url.origin,base)
    assert(!url.searchParams.has('token'))
    const op = req.method+' '+url.pathname
    const chunks=[]
    for await(const data of req) chunks.push(data)
    const body = Buffer.concat(chunks)
    if (op === 'POST /reset') {
      root.clear()
      parts.clear()
      root.set('/DATA',null)
      root.set('/DATA/KeinZugriff',null)
      root.set('/DATA/Fehler.txt',Buffer.from('Original'))
      return reply(200)
    }
    const file = url.searchParams.get('path')
    if (file?.startsWith('/DATA/KeinZugriff')) return reply(403)
    if (file && !valid(file)) return reply(400)
    if (op === 'GET /v1/folder') {
      if (root.get(file)!==null) return reply(404)
      const content = [...root.keys()].filter(p=>split(p)===file).map(path=>({
        name:name(path), path, is_dir:root.get(path)===null, size:root.get(path)?.length||0, modified:'2026-12-29'
      }))
      return reply(200,{content,total:content.length})
    }
    if (op === 'POST /v1/folder') {
      const {path} = JSON.parse(body)
      if (!valid(path) || root.has(path) || root.get(split(path))!==null) return reply(409)
      root.set(path,null)
      return reply(200)
    }
    if (op === 'POST /v2/casaos/file/upload') {
      const form = await new Request(base,{method:'POST',headers:{'content-type':req.headers['content-type']},body}).formData()
      const fields = Object.fromEntries(form.entries())
      const {identifier:id,filename,relativePath,path} = fields
      assert.equal(filename,relativePath)
      assert(valid(path+'/'+filename))
      assert.equal(root.get(path),null)
      const bytes = Buffer.from(await fields.file.arrayBuffer())
      const index = Number(fields.chunkNumber)
      const size = Number(fields.chunkSize)
      assert.equal(Number(fields.currentChunkSize),bytes.length)
      assert(index>=1 && index<=Number(fields.totalChunks))
      if (index===1) parts.set(id,Buffer.alloc(0))
      assert.equal(parts.get(id).length,(index-1)*size)
      parts.set(id,Buffer.concat([parts.get(id),bytes]))
      if (index===Number(fields.totalChunks)) {
        assert.equal(parts.get(id).length,Number(fields.totalSize))
        assert(!root.has(path+'/'+filename))
        root.set(path+'/'+filename,parts.get(id))
        parts.delete(id)
      }
      res.writeHead(200)
      return res.end()
    }
    if (op === 'DELETE /v2/casaos/file/upload') {
      parts.delete(url.searchParams.get('identifier'))
      return reply(200)
    }
    if (op === 'PUT /v1/file/name') {
      const {old_path:old,new_path:next} = JSON.parse(body)
      if (next === '/DATA/Rennen.txt') {
        root.set(next, Buffer.from("Vorhanden"))
        return reply(409)
      }
      if (!valid(next)||root.has(next)||!root.has(old)) return reply(409)
      root.set(next,root.get(old))
      root.delete(old)
      return reply(200)
    }
    if (op === 'GET /v1/file/checksum' && root.get(file)) {
      const bytes = root.get(file)
      return reply(200,{algorithm:'sha256',checksum:file==='/DATA/Fehler.txt'?'0'.repeat(64):sha(bytes), size:bytes.length})
    }
    if (op === 'GET /v1/file' && root.get(file)) {
      const bytes = root.get(file)
      res.writeHead(200,{'Content-Type':'application/octet-stream','Content-Length':bytes.length})
      return res.end(bytes)
    }
    if (op === 'DELETE /v1/batch') {
      assert.equal(url.searchParams.get('to_trash'),'true')
      const paths = JSON.parse(body)
      assert.equal(paths.length,1)
      const [path]=paths
      if (!valid(path) || !root.has(path) || [...root.keys()].some(p=>split(p)===path)) return reply(409)
      root.delete(path)
      return reply(200)
    }
    return reply(404)
  } catch (e) {
    console.error('File contract failed',e.name)
    reply(500)
  }
}
if (pathToFileURL(process.argv[1]).href === import.meta.url)
  createServer(storage).listen(39149,'127.0.0.1',()=>console.log('Local storage fixture ready'))
