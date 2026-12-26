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

// Run the same UI functions with in-memory controls. Never contact an index or
// register an actual torrent while checking routing and consent payloads.
const controls={},calls=[]
const ui=new Function('document','File','calls',code.slice(0,code.indexOf("document.addEventListener('click'"))+`
  config.extra=true
  sites=[{id:'first'},{id:'second'},{id:'custom',group:'mine'},{id:'user_1',group:'mine',format:'rss'}]
  directory=[{id:'yuhua',external:true}]
  newTask=value=>value
  runSources=()=>{throw Error('Private input reached the search pipeline')}
  popup=(_,html)=>{modal.innerHTML=html}
  api=async (name,data)=>{
    calls.push([name,data])
    if(name==='prepare')return {files:[],draft:'pending'}
    return {}
  }
  added=refresh=closeModal=notify=()=>{}
  return {config,search,isDownloadInput,openSiteWindow,publicResult,magnetOption,
          prepare,action,submitText,addBatch,job,jobState,filterTasks,addResult,updateMagnetOption}
`)({querySelector:key=>controls[key]??={}},class File{},calls)

async function checkDownloadUI(){
  const links=[a.uri,'下载地址 “'+a.uri.toUpperCase()+'”',a.uri.replace(':?', '://?'),
    encodeURIComponent(a.uri),encodeURIComponent(encodeURIComponent(a.uri)),
    'mag\u200bnet:?xt=x','URN:BTIH:'+'a'.repeat(40),'d'.repeat(64),'b'.repeat(40),'Z2'.repeat(16),
    'thunder://'+Buffer.from('AA'+a.uri+'ZZ').toString('base64')]
  for(const link of links){
    assert.equal(await ui.search(link),link)
    controls['#query']={value:link}
    assert.equal(await ui.openSiteWindow('yuhua'),link)
  }
  assert.equal(ui.isDownloadInput('Ubuntu 24.04 桌面版'),false)
  assert.equal(calls.length,0)
  assert.equal(ui.publicResult(result[0]),true)
  const mixed=combine({first:{rows:[a]},user_1:{rows:[b]}})[0]
  for(const item of [a,mixed,{sourceIds:['custom']},{sourceIds:['user_1']},{sourceIds:['unknown']}]){
    assert.equal(ui.publicResult(item),false)
  }
  assert.doesNotMatch(ui.magnetOption(),/checked/)
  await ui.prepare(mixed)
  assert.doesNotMatch(controls['#modal'].innerHTML,/checked/)
  await ui.prepare(result[0])
  assert.match(controls['#modal'].innerHTML,/publicMagnet" checked/)
  const field=controls['#publicMagnet']={checked:false}
  await ui.action('commitOnly','pending')
  assert.deepEqual(calls.at(-1),['commit',{draft:'pending',publicMagnet:false}])
  await ui.submitText(a.uri)
  assert.deepEqual(calls.at(-1),['add',{uri:a.uri,publicMagnet:false}])
  field.checked=true
  await ui.submitText(a.uri)
  assert.equal(calls.at(-1)[1].publicMagnet,true)
  const label={hidden:false}
  field.closest=()=>label
  ui.updateMagnetOption('b'.repeat(40))
  assert.equal(field.checked,false,'new input must not inherit consent from another magnet')
  assert.equal(label.hidden,false)
  field.checked=true
  ui.updateMagnetOption(b.uri)
  assert.equal(field.checked,false)
  assert.equal(label.hidden,true)
  await ui.submitText(a.uri+'\n'+b.uri)
  assert.doesNotMatch(controls['#modal'].innerHTML,/checked/)
  field.checked=true
  await ui.addBatch()
  assert.deepEqual(calls.slice(-2).map(([,data])=>data.publicMagnet),[true,false])
  const task={id:'id',state:'metadata',diagnosis:'<x>',metadataStatus:'HTTPS <y>',trackerCount:3,trackerOK:2,trackerFailed:1,webSeedCount:1}
  assert.match(ui.job(task),/askBoost/)
  assert.match(ui.job(task),/响应 2，失败 1/)
  assert.match(ui.job(task),/HTTPS &lt;y&gt;/)
  assert.doesNotMatch(ui.job(task),/<x>|<y>/)
  assert.match(ui.job({...task,publicMagnet:true}),/重新寻源/)
  const tasks=['paused','error','done','waiting','checking','metadata','downloading'].map((state,i)=>({
    ...task,id:String(i).repeat(40),state,name:'Ubuntu '+i,meta:state!=='metadata'
  }))
  const matches=(tab,q='')=>ui.filterTasks(tasks,tab,q).map(j=>j.state)
  assert.deepEqual(matches('active'),['waiting','checking','metadata','downloading'])
  assert.deepEqual(matches('waiting'),['waiting','metadata'])
  assert.deepEqual(matches('error'),['error'])
  assert.deepEqual(matches('all',' uBunTu 4 '),['checking'])
  assert.deepEqual(matches('all','3'.repeat(15)),['waiting'])
  assert.deepEqual(matches('all','magnet:?xt=urn%3Abtih%3A'+'0'.repeat(40)+'&dn=Movie'),['paused'])
  assert.deepEqual(matches('done','not-found'),[])
  const broken={...tasks[1],unavailable:true,name:'<k>',error:'<error>'}
  assert.match(ui.job(broken),/修复任务/)
  const reselect=ui.job({...task,state:'paused',meta:true,needsSelection:true})
  assert.match(reselect,/重新选文件/)
  assert.doesNotMatch(reselect,/data-act="resume"/)
  assert.doesNotMatch(ui.job(broken),/data-act="(?:resume|details|open)"|<error>/)
  ui.jobState.tasks=[broken]
  await ui.action('recoverJob',broken.id)
  assert.match(controls['#modal'].innerHTML,/同一哈希/)
  assert.match(controls['#modal'].innerHTML,/&lt;k&gt;/)
  assert.match(ui.addResult({duplicate:true}),/没有新的来源/)
  assert.match(ui.addResult({duplicate:true,supplemented:true,metadataAdded:true,sourcesAdded:2,paused:true}),/补全文件列表.*新增 2.*继续/)
  assert.match(ui.addResult({duplicate:true,supplemented:true,recovered:true}),/修复原任务/)
  // Job refresh preserves the controls while progress and diagnostics change.
  const buttons={writes:0,contains:()=>false,querySelector:()=>null,set innerHTML(value){this.writes++;this.last=value}}
  const status={},row={firstElementChild:{},querySelector:key=>key==='.btns'?buttons:status}
  ui.job(task,row)
  ui.job({...task,trackerOK:3,diagnosis:'等待节点'},row)
  assert.equal(status.textContent,'等待节点')
  assert.match(row.firstElementChild.innerHTML,/响应 3/)
  assert.equal(buttons.writes,1)
  ui.job({...task,state:'paused'},row)
  assert.equal(buttons.writes,2)
  assert.match(buttons.last,/继续/)
  console.log('Task filters, recovery, duplicate status and stable controls passed')
  const before=calls.length
  await ui.action('askBoost','id')
  assert.equal(calls.length,before)
  assert.match(controls['#modal'].innerHTML,/iTorrents.*哈希.*IP.*私有/)
  await ui.action('boost','id')
  assert.deepEqual(calls.at(-1),['act',{id:'id',op:'boost',link:''}])
  ui.config.extra=false
  assert.match(ui.magnetOption(true),/disabled/)
  await ui.action('askBoost','id')
  assert.match(controls['#modal'].innerHTML,/前往设置/)
  console.log('Local link routing, magnet consent, download diagnostics and discovery actions passed')
}
checkDownloadUI().catch(e=>{console.error(e);process.exitCode=1})
