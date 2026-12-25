const fs=require('node:fs'),assert=require('node:assert/strict')
const code=fs.readFileSync(__dirname+'/../app/app.js','utf-8')
const combine=new Function('pipelines','const page="test";let results;\n'+code.slice(code.indexOf('function combine()'),code.indexOf('async function runSources('))+'\ncombine();return results')
const a={uri:'magnet:?xt=urn:btih:'+'a'.repeat(40),title:'A',source:'first',seeds:2,dedupeKey:'urn:btih:'+'a'.repeat(40)}
const b={...a,source:'second',seeds:12,magnet:a.uri,uri:'https://example.org/a.torrent'}
const c={source:'second',title:'C',uri:'https://example.org/c.torrent'}
const d={source:'first',title:'D',uri:'https://example.org/d.torrent'}
const result=combine({first:{rows:[a,d]},second:{rows:[c,b]}})
assert.deepEqual(result.map(r=>r.title),['A','C','D'])
assert.equal(result[0].metadataUrl,b.uri)
assert.deepEqual(result[0].origins,['first','second'])
assert.equal(result[0].seeds,12)
assert.equal(combine({first:{rows:[a]},user_1:{rows:[b]}})[0].metadataUrl,undefined)
console.log('Cross-site ordering, deduplication, source attribution and metadata preference passed')
