const $=q=>document.querySelector(q),view=$('#view'),modal=$('#modal'),toastBox=$('#toast')
const token=$('meta[name=session]').content
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))
const glyph={
directory:'<circle cx="12" cy="12" r="9"/><ellipse cx="12" cy="12" rx="4" ry="9"/><path d="M3 12h18"/>',
external:'<path d="M9 6H5a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2v-4M13 3h8v8m0-8L10 14"/>',
search:'<circle cx="10.5" cy="10.5" r="7.5"/><path d="m16 16 5 5"/>',
download:'<path d="M12 3v12m-5-5 5 5 5-5M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/>',
stream:'<path d="M6 18a5 5 0 0 1-1-9.9A7.5 7.5 0 0 1 19 9a4.6 4.6 0 0 1-1 9"/><path d="m10 11 6 4-6 4Z"/>',
star:'<path d="m12 2 3.2 6.6 7.3 1-5.2 5.1 1.2 7.3-6.5-3.5L5.5 22l1.2-7.3-5.2-5.1 7.3-1Z"/>',
settings:'<path d="M4 6h6m4 0h6M4 18h10m4 0h2M4 12h1m4 0h11"/><circle cx="12" cy="6" r="2.1"/><circle cx="7" cy="12" r="2.1"/><circle cx="16" cy="18" r="2.1"/>',
quit:'<path d="M12 2v9M6 5a9 9 0 1 0 12 0"/>',
folder:'<path d="M3 7V5a1 1 0 0 1 1-1h5l3 3h8a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1ZM3 9h18"/>',
plus:'<path d="M5 12h14M12 5v14"/>',close:'<path d="m6 6 12 12M6 18 18 6"/>',
down:'<path d="M12 3v17m-6-6 6 6 6-6"/>',up:'<path d="M12 21V4m-6 6 6-6 6 6"/>',
play:'<path d="M6 4.8a.8.8 0 0 1 1.2-.7l12 7.2a.8.8 0 0 1 0 1.4l-12 7.2a.8.8 0 0 1-1.2-.7Z"/>',
video:'<rect x="3" y="4" width="18" height="16" rx="3"/><path d="M10 9v6l5-3Z"/>',
audio:'<path d="M8 18V6l12-3v12M8 10l12-3"/><ellipse cx="5" cy="18" rx="3" ry="2.5"/><ellipse cx="17" cy="15" rx="3" ry="2.5"/>',
book:'<path d="M5 18V5a2 2 0 0 1 2-2h12v18H7a2 2 0 1 1 0-4h12M9 8h6"/>',
software:'<rect x="3" y="4" width="18" height="13" rx="2"/><path d="M8 21h8M12 17v4M7 8l3 3-3 3m6 0h3"/>',
other:'<ellipse cx="12" cy="5" rx="8" ry="3"/><path d="M4 5v14c0 4 16 4 16 0V5M4 12c0 4 16 4 16 0"/>',
link:'<path d="m10 14 4-4m-5 1 4-4a4.3 4.3 0 1 1 6 6l-3 3m-1-3-4 4a4.3 4.3 0 1 1-6-6l3-3"/>',
pause:'<path d="M8 5v14M16 5v14" stroke-width="3"/>',trash:'<path d="M3 6h18M9 6V3h6v3M6 6l1 15h10l1-15M10 10v7m4-7v7"/>',
retry:'<path d="M20 9a8.5 8.5 0 1 0-1 8M20 3v6h-6"/>',list:'<path d="M4 6h.1M4 12h.1M4 18h.1M9 6h11M9 12h11M9 18h11"/>',
file:'<path d="M5 3h9l5 5v13H5ZM14 3v6h5M9 13h6m-6 4h6"/>',
more:'<path stroke-width="3" d="M5 12h.1M12 12h.1M19 12h.1"/>'
}
function ico(key){return '<svg aria-hidden="true" class="ico" viewBox="0 0 24 24">'+(glyph[key]||'')+'</svg>'}
function btn(act,key,label='',css='',id='',title=''){
  const hint=title||label
  return `<button type="button" class="${css}" data-act="${act}" data-id="${esc(id)}" title="${esc(hint)}" aria-label="${esc(hint)}">${key?ico(key):''}${label?'<span>'+esc(label)+'</span>':''}</button>`
}
function size(n,rate=false){
  if(!n) return rate?'0 B/s':'—'
  const i=Math.min(4,Math.max(0,Math.floor(Math.log(n)/Math.log(1024))))
  return (n/1024**i).toFixed(i?1:0).replace(/\.0$/,'')+' '+['B','KB','MB','GB','TB'][i]+(rate?'/s':'')
}
function options(map,key){return Object.entries(map).map(([k,n])=>`<option value="${esc(k)}" ${k==key?'selected':''}>${esc(n)}</option>`).join('')}
function tabs(map,key,act){return '<div class="tabs">'+Object.entries(map).map(([k,n])=>btn(act,'',n,k===key?'active':'',k)).join('')+'</div>'}
const kinds={all:'全部',video:'视频',audio:'音频',book:'图书',software:'软件',other:'其他'}
const pages={search:'资源搜索',directory:'磁力网站',download:'下载管理',stream:'云播放',star:'我的收藏',settings:'偏好设置'}
const states={metadata:'获取种子信息',checking:'正在校验',downloading:'下载中',waiting:'等待节点',done:'已完成',error:'出现错误',paused:'已暂停'}
let sites=[],groups={},sources={},siteDraft=[],newId=0,expanded=false
const formats={torznab:'Torznab',rss:'RSS / Atom',json:'JSON'}
// The catalogue can also include web-only listings. Only searchable adapters
// participate in source settings and concurrent searches.
let directory=[],directoryGroup='all',directoryFilter='',queryDraft='',savingSwitch=false
const subjectSites=new Set(['garden','moe','mikan','dmhy','acgnx','acgrip','anibt','kisssub','comicat','miobt','nyaa','animetosho','yts'])
const directoryGroups={zh:'中文综合',world:'海外综合',media:'动漫与影视',domestic:'国内镜像',open:'开源与知识',mine:'我的接口'}
function category(s){
  if(s.general)return s.group
  if(subjectSites.has(s.id))return 'media'
  if(s.id==='academic')return 'open'
  return s.group
}
function siteLink(s,body,css=''){
  if(!/^https?:\/\//i.test(s.home))return ''
  return `<a class="${css}" href="${esc(s.home)}" target="_blank" rel="noopener noreferrer" title="打开${esc(s.name)}网站" aria-label="打开${esc(s.name)}网站">${body}${ico('external')}</a>`
}
function sitePortal(s,compact=false){
  if(s.id!=='yuhua')return siteLink(s,compact?esc(s.name)+' · 网页':'打开网站',compact?'webQuick':'jumpSite')
  const tip='雨花阁网页搜索，可能需要在站内完成验证'
  return `<button type="button" data-act="siteWindow" data-id="yuhua" class="${compact?'webQuick yuhuaQuick':'goSearch'}" aria-label="雨花阁网页搜索" title="${tip}">${compact?'<span>雨花阁</span><small>网页搜索</small>':'网页搜索'}${ico('external')}</button>`
}
// Inspect a copy only. Decoding the actual link can break signed tracker URLs.
function isDownloadInput(text){
  let value=text.normalize('NFKC').replace(/[\u200b-\u200d\ufeff]/g,'')
  for(let i=0;i<2&&value.includes('%');i++){
    value=value.replace(/%([0-7][0-9a-f])/gi,(_,n)=>String.fromCharCode(parseInt(n,16)))
  }
  return /(?:magnet|thunder)\s*:|https?:\/\/|urn\s*:\s*bt(?:ih|mh)\s*:|[a-f0-9]{40}|[a-z2-7]{32}/i.test(value)
}
async function openSiteWindow(id){
  const s=directory.find(s=>s.id===id&&s.external)
  if(!s||id!=='yuhua')return
  let term=($('#query')?.value??queryDraft).trim()
  // Links, hashes and local paths belong in a download task, never a site query.
  if(isDownloadInput(term))return newTask(term)
  if(/(?:[a-z][a-z0-9+.-]*:|\/\/|\\\\|\.torrent(?:\b|$))/i.test(term.normalize('NFKC'))){
    term=''
    notify('已保留链接或哈希，仅打开雨花阁首页')
  }
  const {url}=await api('site-url',{source:id,query:term.slice(0,256)})
  const target=new URL(url)
  if(target.protocol!=='https:'||target.origin!==new URL(s.home).origin||target.username||target.password)throw Error('无法识别站点地址')
  window.open(target.href,'_blank','noopener,noreferrer')
}
function directorySites(){
  return [...directory].sort((a,b)=>Number(b.id==='yuhua')-Number(a.id==='yuhua')||Number(!!b.general)-Number(!!a.general))
}
function quickSites(){
  const pool=directorySites()
  const identify=id=>pool.find(s=>s.id===id)
  const general=pool.filter(s=>s.general||['yuhua','magivo','kitty','knaben','btdig','torrentscsv'].includes(s.id))
  const zh=general.filter(s=>s.group==='zh'&&!['magivo','kitty','yuhua'].includes(s.id))
  const featured=[...new Set([identify('yuhua'),identify('magivo'),...zh.slice(0,1),identify('kitty'),identify('knaben'),identify('btdig'),...general])].filter(Boolean).slice(0,6)
  const current=identify(source)
  if(current&&!featured.includes(current))featured[Math.max(1,featured.length-1)]=current
  const cells=featured.map(s=>{
    const label=s.id==='kitty'?'Torrent Kitty':s.name
    if(s.external)return sitePortal(s,true)
    const tip=s.enabled?'选择 '+s.name+' 搜索':'启用 '+s.name+' 后搜索'
    return `<button type="button" class="webQuick" aria-pressed="${source===s.id}" title="${esc(tip)}" data-act="pickSource" data-id="${esc(s.id)}"><i class="${s.enabled?'on':''}"></i><span>${esc(label)}</span></button>`
  }).join('')
  return `<div class="shortcutTitle">${ico('directory')}磁力网站</div><div class="shortcutBtns">${cells}</div><div class="space"></div>${btn('directory','','查看全部 ›','seeSites')}`
}
function siteDirectory(){
  const labels={all:'全部'}
  for(const [k,label] of Object.entries(directoryGroups))if(directory.some(s=>category(s)===k))labels[k]=label
  if(!labels[directoryGroup])directoryGroup='all'
  view.innerHTML=`<div class="directoryIntro"><div><strong>${directory.length} 个网站与目录</strong><small>${sites.filter(s=>s.enabled).length} 个已加入聚合搜索</small></div>
   <div class="space"></div><label class="directorySearch">${ico('search')}<input id="findSite" type="search" maxlength="60" placeholder="查找网站或域名" aria-label="查找网站或域名" value="${esc(directoryFilter)}"></label>
   ${btn('manageSites','settings','管理来源','primary')}</div>
   <div class="directoryTabs">${tabs(labels,directoryGroup,'filterGroup')}</div>
   <div id="directoryList"></div>`
  drawDirectory()
}
function drawDirectory(){
  const needle=directoryFilter.trim().toLowerCase()
  const matches=directorySites().filter(s=>[s.name,s.info,s.home].join(' ').toLowerCase().includes(needle))
  $('#directoryList').innerHTML=Object.entries(directoryGroups).map(([key,title])=>{
    if(directoryGroup!=='all'&&key!==directoryGroup)return ''
    const rows=matches.filter(s=>category(s)===key)
    if(!rows.length)return ''
    return `<section class="directoryBlock"><div class="groupHead"><h2>${esc(title)}</h2><span class="count">${rows.length}</span>
      ${key==='domestic'?'<small>按发行版检索镜像目录</small>':''}</div>
      <div class="directoryGrid">${rows.map(siteTile).join('')}</div></section>`
  }).join('')||empty('directory','没有匹配的网站','可以换个名称，或切换到全部分类。',btn('clearSiteFilter','','显示全部','outline'))
}
function siteTile(s){
  const label=esc(s.name)
  const badge=s.name.match(/^[A-Za-z]/)?s.name.slice(0,2).toUpperCase():Array.from(s.name)[0]
  const state=s.external?'<small>仅网页</small>':`<button type="button" role="switch" aria-label="${label}聚合搜索" aria-checked="${s.enabled}" class="siteSwitch" data-id="${esc(s.id)}" data-act="toggleSite" title="${s.enabled?'关闭':'开启'}${label}聚合搜索"><span>${s.enabled?'已开启':'已关闭'}</span><i></i></button>`
  const cta=s.external?sitePortal(s):btn('pickSource','search',s.enabled?'单站搜索':'启用并搜索','goSearch',s.id,'在'+s.name+'搜索')
  return `<article class="siteTile panel" data-group="${esc(category(s))}"><div class="tileHeader"><span class="tileBadge" aria-hidden="true">${esc(badge)}</span>
   <h3 title="${label}">${label}</h3><div class="space"></div>${state}</div>
   <p title="${esc(s.info)}">${esc(s.info)}</p><div class="tileActions">${s.external?'<small>可能需要站内验证</small>':siteLink(s,'官网','jumpSite')}<div class="space"></div>${cta}</div></article>`
}
async function setSite(id,enabled){
  if(savingSwitch)throw Error('正在保存来源，请稍后再试')
  const row=sites.find(s=>s.id===id)
  if(!row)throw Error('来源不存在，请重新打开应用')
  if(row.enabled===enabled)return
  const switches=Object.fromEntries(sites.map(s=>[s.id,s.id===id?enabled:s.enabled]))
  const entries=sites.filter(s=>s.format).map(s=>({id:s.id,name:s.name,type:s.format}))
  savingSwitch=true
  try{
    const data=await api('sources',{switches,entries})
    updateSources(data)
    if(!enabled&&(pipelines[id]||id==='archive'&&pipelines.archive_video)){
      delete pipelines[id]
      if(id==='archive')delete pipelines.archive_video
      combine()
    }
    if(page==='directory')siteDirectory()
    if(page==='search'){
      $('#source').innerHTML=selector()
      $('#quickSites').innerHTML=quickSites()
      $('#homeSiteCount').textContent=sites.filter(s=>s.enabled).length+'/'+sites.length
    }
  }finally{savingSwitch=false}
}
async function pickSource(id,enable=false){
  const row=sites.find(s=>s.id===id)
  if(!row)return
  if(!row.enabled){
    if(!enable)return confirmAction('启用'+row.name+'？','启用后，在聚合搜索和单站搜索时会向该站点查询。','启用并搜索','enableAndPick',id)
    await setSite(id,true)
    closeModal()
  }
  const typed=$('#query')?.value??queryDraft
  source=id
  if(page!=='search')route('search')
  $('#source').value=id
  $('#quickSites').innerHTML=quickSites()
  $('#query').value=typed
  $('#query').focus()
  if(typed.trim())return search(typed)
  if(query)await search('')
}
function updateSources(data){
  directory=data.sites
  sites=directory.filter(s=>!s.external);groups=data.groups
  sources={all:'全部来源',builtin:'本地精选'}
  const active=sites.filter(s=>s.enabled)
  for(const [group,name] of Object.entries(groups))if(active.some(s=>s.group===group))sources['group_'+group]=name
  for(const s of active)sources[s.id]=s.name
  if(sources.archive)sources.archive_video='影音专题'
  if(!Object.hasOwn(sources,source))source='all'
}
function selector(){
  const choices={all:sources.all,builtin:sources.builtin}
  if(sources.archive_video)choices.archive_video=sources.archive_video
  for(const k in sources)if(k.startsWith('group_'))choices[k]=sources[k]
  let html=options(choices,source)
  for(const [k,name] of Object.entries(groups)){
    const active=sites.filter(s=>s.group===k&&s.enabled)
    if(active.length)html+=`<optgroup label="${esc(name)}">${options(Object.fromEntries(active.map(s=>[s.id,s.name])),source)}</optgroup>`
  }
  return html
}
function manager(){
  popup('管理来源',`<div class="siteLead"><div><strong id="siteCount"></strong><div>只在搜索时查询已选站点。可在搜索框左侧限定分组或单站。</div></div>${btn('addSite','plus','添加接口','soft')}</div>
    <div class="siteControls">${btn('enableSites','','全选','outline','yes')}${btn('enableSites','','全部关闭','outline','no')}${btn('enableSites','','恢复推荐','','default')}</div>
    <div class="siteScroll"></div><div class="footer">${btn('close','','取消','outline')}${btn('saveSites','','保存来源','primary')}</div>`,'wide sitePanel')
  siteDraft=sites.map(s=>({...s}))
  siteRows()
}
function siteRows(){
  $('.siteScroll').innerHTML=Object.entries(groups).map(([key,name])=>{
    const rows=siteDraft.filter(s=>s.group===key)
    if(!rows.length)return ''
    return `<div class="siteTitle"><b>${esc(name)}</b><small>${rows.length} 个</small><div class="space"></div>${btn('switchGroup','','切换全选','',key)}</div>
     <div class="siteGrid">${rows.map(s=>`<div class="siteCard">
       <label><input type="checkbox" class="siteBox" data-id="${esc(s.id)}" ${s.enabled?'checked':''} aria-label="${esc(s.name)}">
       <span><strong>${esc(s.name)}</strong><small title="${esc(s.info)}">${esc(s.info)}</small></span></label>
       ${s.home?`<a href="${esc(s.home)}" target="_blank" rel="noreferrer noopener" title="访问${esc(s.name)}" aria-label="访问${esc(s.name)}">↗</a>`:s.format?btn('removeSite','close','','icon',s.id,'移除此接口'):''}</div>`).join('')}</div>`
  }).join('')
  siteCounter()
}
function siteCounter(){
  $('#siteCount').textContent='已启用 '+siteDraft.filter(s=>s.enabled).length+' / '+siteDraft.length+' 个来源'
}
function addSite(){
  const panel=$('.sitePanel')
  panel.insertAdjacentHTML('beforeend',`<form id="addSource" autocomplete="off">
    <label>接口类型<select name="type" class="field" id="siteType">${options(formats,'torznab')}</select></label>
    <label>名称<input required maxlength="32" class="field" name="name" placeholder="便于识别的站点名称"></label>
    <label>地址<input required maxlength="8192" class="field" name="url" placeholder="https://…"></label>
    <label id="siteKey">API Key<input type="password" autocomplete="new-password" class="field" name="key" maxlength="4096" placeholder="选填"></label>
    <p class="note" id="siteHint"></p>
    <div class="footer">${btn('cancelSite','','返回','outline')}<button class="primary">加入列表</button></div></form>`)
  siteHint();$('#siteType').focus()
}
function siteHint(){
  const tor=$('#siteType').value==='torznab'
  $('#siteKey').hidden=!tor
  $('#siteHint').textContent=tor?'请使用可信的 Torznab 服务。只填 API 端点，密钥单独保存。':'使用可信接口，地址中可用 {q} 表示关键词，{page} 表示页码。固定订阅在本机按标题筛选。只接受磁链、BT 哈希或种子文件链接。'
}
function queueSite(form){
  const data=Object.fromEntries(new FormData(form))
  const type=data.type
  data.name=data.name.trim();data.url=data.url.trim()
  if(siteDraft.filter(s=>s.format).length>=24)throw Error('最多添加 24 个扩展接口')
  if(!data.name||siteDraft.some(s=>s.name.toLowerCase()===data.name.toLowerCase()))throw Error('请填写不重复的站点名称')
  let url
  try{url=new URL(data.url)}catch{throw Error('请输入有效的接口地址')}
  if(!['https:','http:'].includes(url.protocol)||url.username||url.password||url.hash||/[^\x21-\x7E]|\\/.test(data.url)||/[{}]/.test(url.host)||/[{}]/.test(data.url.replaceAll('{q}','').replaceAll('{page}','')))throw Error('请填写规范的 HTTP 或 HTTPS 地址，中文链接请先编码')
  if(type==='torznab'&&(url.search||data.url.includes('{')))throw Error('Torznab 地址不能带查询参数')
  if(type!=='torznab')delete data.key
  siteDraft.push({...data,id:'new_'+(++newId),format:type,enabled:true,default:true,group:'mine',info:formats[type]+' · '+url.hostname})
  form.remove();siteRows();$('.siteScroll').scrollTop=$('.siteScroll').scrollHeight
}
async function saveSites(){
  const switches=Object.fromEntries(siteDraft.map(s=>[s.id,s.enabled]))
  const entries=siteDraft.filter(s=>s.format).map(s=>({id:s.id,name:s.name,type:s.format,url:s.url,key:s.key}))
  const data=await api('sources',{switches,entries})
  const typed=$('#query')?.value??queryDraft
  closeModal();applyData(data)
  if(page==='search'||page==='directory'){
    if(page==='search')catalogPage()
    if(query)await search('')
    queryDraft=typed
    if(page==='search')$('#query').value=typed
    if(page==='directory')siteDirectory()
  }
  notify('来源已保存，下一次搜索将使用新选择')
}
let pipelines={},positions={},choice=null,focusItem=null,searchLimit=80
let downloading=false,batch=null,taskFilter='',lookupController=null,refreshId=0
let page='search',kind='all',sort='best',source='all',query='',tab='all',config={},stars=[],version='',results=[],showing=[],searchSeq=0,stopped=false,failed=false,jobState={tasks:[]},detail=null,cloudTask=null,toastTimer,activeModal=0
async function api(act,data={},opts={}){
  const file=data instanceof File
  let res
  try{res=await fetch('/api/'+act,{...opts,method:'POST',headers:{'X-Session':token,'Content-Type':file?'application/x-bittorrent':'application/json'},body:file?data:JSON.stringify(data)})}
  catch{throw Error('无法连接本地程序，请重新打开磁涌')}
  const answer=await res.json()
  if(!res.ok)throw Error(answer.error||'请求失败')
  return answer
}
function notify(msg){
  const parent=modal.open?modal:document.body
  parent.append(toastBox);toastBox.textContent=msg;toastBox.className='show'
  clearTimeout(toastTimer);toastTimer=setTimeout(()=>toastBox.className='',3300)
}
function closeModal(){
  const player=$('video')
  if(player){player.savePos?.();player.savePos=null;player.pause();player.removeAttribute('src');player.load();if(page==='download')renderTasks()}
  choice=null;focusItem=null;siteDraft=[]
  document.body.append(toastBox);toastBox.className=''
  if(modal.open)modal.close()
  modal.innerHTML='';activeModal++
}
function popup(title,content,css=''){
  closeModal()
  modal.className=css
  modal.innerHTML=`<div class="head"><h2>${esc(title)}</h2><div class="space"></div>${btn('close','close','','icon','','关闭')}</div>`+content
  modal.showModal()
}
function confirmAction(title,msg,label,act,id,css='primary'){
  popup(title,`<p class="note">${esc(msg)}</p><div class="footer">${btn('close','','取消','outline')}${btn(act,'',label,css,id)}</div>`)
}
function empty(key,title,subtitle,action=''){return `<div class="empty">${ico(key)}<h3>${esc(title)}</h3><p>${esc(subtitle)}</p>${action}</div>`}
function wave(){
  let s='<svg aria-hidden="true" class="waves" viewBox="0 0 1000 215" preserveAspectRatio="none" fill="none"><defs><linearGradient id="flow"><stop stop-color="#63ffe2" stop-opacity="0"/><stop offset="1" stop-color="#60fadd" stop-opacity=".5"/></linearGradient></defs>'
  for(let i=0;i<45;i++)s+=`<path d="M210 ${165-i} C430 ${210-i*4} 585 ${-180+i*7} 768 ${59+i*2} S960 ${-42+i*4} 1130 ${-90+i*2}" stroke="url(#flow)" stroke-width=".85"/>`
  return s+'</svg>'
}
function thumb(r){
  const scenes=[
    ['#ace6ef','#fff8ca','#74c793','#339679','M0 34 Q12 19 26 31 T60 20V50H0Z','M0 38 Q20 33 33 38 T60 31V50H0Z'],
    ['#ffc691','#fff0c1','#cf7359','#714863','M0 41 18 16 26 28 35 11 60 42V50H0Z','M0 36 11 29 27 41 45 21 60 35V50H0Z'],
    ['#433d7d','#fac08e','#a37bbf','#625498','M0 38Q17 17 36 35T60 18V50H0Z','M0 29Q23 49 39 35T60 37V50H0Z'],
    ['#32627b','#b7f4f1','#215376','#112f4b','M0 19H7V26H12V13H19V31H32V22H42V30H54V16H60V50H0Z','M0 29H12V39H23V25H34V36H42V20H50V35H60V50H0Z']
  ]
  const index=['big-buck','sintel','cosmos','tears-of'].findIndex(t=>r.uri.startsWith('https://webtorrent.io/torrents/'+t))
  if(index<0)return '<span class="thumb '+(Object.hasOwn(kinds,r.kind)?r.kind:'other')+'">'+ico(r.kind)+'</span>'
  const [sky,sun,far,near,path,hill]=scenes[index]
  const comet=index===2?'<ellipse cx="34" cy="15" rx="17" ry="3" transform="rotate(-22 34 15)" stroke="#ffdea5" fill="none"/>':''
  return `<span class="thumb"><svg class="art" viewBox="0 0 56 50" preserveAspectRatio="xMidYMid slice"><rect width="56" height="50" fill="${sky}"/><circle cx="34" cy="15" r="${index===2?9:7}" fill="${sun}"/>${comet}<path d="${path}" fill="${far}"/><path d="${hill}" fill="${near}"/></svg></span>`
}
function nav(){
  const labels={...pages,settings:'设置',quit:'退出程序'}
  const b=k=>btn(k,k,labels[k],page===k?'active':'').replace('</button>',k==='download'?'<b id="jobs"></b></button>':'</button>')
  $('#nav').innerHTML=['search','directory','download','stream','star'].map(b).join('')
  $('#lower').innerHTML=b('settings')+b('quit')
  $('#heading').textContent=pages[page]
  $('#folder').innerHTML=ico('folder')+'下载目录'
  $('#new').innerHTML=ico('plus')+'新建任务'
  $('#jobs').textContent=jobState.tasks.length||''
}
function route(p){
  if(page==='search'&&$('#query'))queryDraft=$('#query').value
  if(modal.open)closeModal()
  page=p;kind='all';tab='all';nav();window.scrollTo(0,0)
  if(page==='search'||page==='star')catalogPage()
  if(page==='directory')siteDirectory()
  if(page==='download')downloads()
  if(page==='settings')settings()
  if(page==='stream')cloudPage()
}
function catalogPage(){
  const hero=`<section class="hero">${wave()}<div class="hero-head"><h2>磁力搜索</h2><div class="flex"><button type="button" data-act="manageSites" class="manageSites" aria-label="管理来源">${ico('settings')} 管理来源 <b id="homeSiteCount">${sites.filter(s=>s.enabled).length}/${sites.length}</b></button><span class="hotkey"><kbd>Ctrl</kbd> + <kbd>K</kbd></span></div></div><form id="searchForm" class="search">
    <select aria-label="搜索来源" id="source">${selector()}</select><div class="sep"></div>
    <input id="query" autocomplete="off" maxlength="64000" aria-label="搜索关键词或磁力链接" value="${esc(queryDraft)}" placeholder="输入关键词、磁力链接或种子地址">
    <button class="primary">${ico('search')}<span>搜索</span></button>
    </form><div class="tags">试试搜索 ${['动画','纪录片','中文维基百科','Sintel','Ubuntu'].map(t=>btn('tag','',t,'',t)).join('')}</div></section><section id="quickSites" class="quickSites panel" aria-label="常用磁力网站">${quickSites()}</section>`
  view.innerHTML=(page==='search'?hero:'')+'<section id="list"></section>'
  renderList()
}
function statusStrip(){
  const all=Object.entries(pipelines)
  const includesLocal=all.length>1&&'builtin' in pipelines
  const pending=all.filter(([,p])=>p.pending||p.queued).length
  const errors=all.filter(([,p])=>p.err).length
  const good=all.filter(([,p])=>p.count).length
  const single=all.length===1&&sites.find(s=>s.id===all[0][0])
  const cells=all.map(([k,p])=>{
    const state=p.queued?'queued':p.pending?'loading':p.err?'issue':'ok'
    const metric=p.queued?'等待':p.pending?'搜索中':p.err?'重试':p.count+' 条'+(p.cached?' · 缓存':'')
    return `<button type="button" data-act="retrySource" data-id="${esc(k)}" class="provider ${state}" title="${esc(p.err||'重新查询此来源')}" ${p.pending||p.queued?'disabled':''}><i></i>${esc(sources[k])}<small>${metric}</small></button>`
  }).join('')
  const show=expanded||all.length<=3
  return `<div class="searchProgress"><div class="flex">
    ${pending?'<span class="load"></span>':'<i class="finished">✓</i>'}
    <b>${all.length-pending} / ${all.length} 已完成${includesLocal?'（含本地）':''}</b><span>${good} 个来源有结果</span>
    ${errors?btn('retryErrors','retry','重试 '+errors+' 项','warnBtn'):''}
    <div class="space"></div>${single?siteLink(single,'打开'+single.name+'网站','jumpSite'):''}${all.length>3?btn('expandSources','',show?'收起明细':'查看明细','outline'):''}${btn('reset','close','清除搜索','')}
  </div>${show?'<div class="sources">'+cells+'</div>':''}</div>`
}
function renderList(){
  if(!$('#list'))return
  const searching=page==='search',pending=searching&&Object.values(pipelines).some(p=>p.pending||p.queued)
  const rows=searching?results:stars
  showing=rows.filter(r=>kind==='all'||kind===r.kind)
  if(sort==='size')showing.sort((a,b)=>b.size-a.size)
  if(sort==='seeds')showing.sort((a,b)=>(b.seeds??-1)-(a.seeds??-1))
  if(sort==='play')showing.sort((a,b)=>Number(canPlay(b))-Number(canPlay(a)))
  const title=searching?(query?'搜索结果':'精选资源'):'已收藏'
  let html=searching&&query?statusStrip():''
  html+=`<div class="head"><h2>${title}</h2><span class="count">${showing.length}</span><div class="space"></div>${tabs(kinds,kind,'kind')}<select id="sort" class="sort" aria-label="排序">${options({best:'默认排序',size:'体积从大到小',seeds:'做种数优先',play:'可云播优先'},sort)}</select></div>`
  const errors=Object.values(pipelines).map(x=>x.err).filter(Boolean)
  if(searching&&errors.length&&(expanded||Object.keys(pipelines).length<=3))html+='<div class="warning">'+errors.map(esc).join(' · ')+'</div>'
  const header='<div class="entry labels"><span>资源名称</span><span class="source">来源</span><span>大小</span><span>操作</span></div>'
  const list=showing.slice(0,searchLimit).map(row).join('')
  const blank=pending?'<div class="empty"><span class="load"></span>正在查找匹配资源…</div>':!searching&&!rows.length?empty('star','还没有收藏','点击资源旁的星标，即可保存到这里。',btn('search','search','去搜索','primary')):empty('search','没有找到匹配的资源','可以换个关键词或分类，也可在管理来源里开启更多站点。',btn('manageSites','settings','管理来源','outline'))
  const more=showing.length>searchLimit||searching&&Object.values(pipelines).some(p=>p.more)
  $('#list').innerHTML=html+'<div class="panel">'+(list?header+list:blank)+'</div>'+(more?'<div class="flex" style="justify-content:center;margin-top:20px">'+btn('nextPage','down','加载更多结果','outline')+'</div>':'')
}
function canPlay(r){return Boolean(r.stream||r.source==='Internet Archive'&&['audio','video'].includes(r.kind))}
function row(r,i){
  const fav=stars.some(x=>x.uri===r.uri)
  const play=canPlay(r)?btn('direct','play','云播','soft',i):''
  const text=(r.description||kinds[r.kind]||'其他')+(r.seeds!=null?' · '+r.seeds+' 人做种':'')
  return `<div class="entry"><div class="info">${thumb(r)}<div class="copy"><strong title="${esc(r.title)}">${esc(r.title)}</strong><small title="${esc(text)}">${esc(text)}</small></div></div><span class="source" title="${esc(r.origins?.join(' · ')||r.source)}">${esc(r.source)}${r.origins?.length>1?' <em>+'+(r.origins.length-1)+'</em>':''}</span><span class="size">${size(r.size)}</span><div class="btns">${play}${btn('get','download','下载','outline',i)}${btn('fav','star','','icon'+(fav?' on':''),i,fav?'取消收藏':'收藏')}${btn('more','more','','icon',i,'资源详情与复制磁链')}</div></div>`
}
function combine(){
  const map=new Map(),lists=Object.entries(pipelines).map(([id,p])=>({id,rows:p.rows}))
  // Interleave results so the first site cannot occupy the entire first screen.
  for(let i=0;i<Math.max(0,...lists.map(l=>l.rows.length));i++){
    for(const list of lists){
      const item=list.rows[i]
      if(!item)continue
      const key=item.dedupeKey||item.uri,prior=map.get(key)
      if(!prior)map.set(key,{...item,origins:[item.source],sourceIds:[list.id]})
      else{
        if(!prior.origins.includes(item.source))prior.origins.push(item.source)
        if(!prior.sourceIds.includes(list.id))prior.sourceIds.push(list.id)
        // Preserve the displayed URI as the bookmark identifier. Use a publisher's
        // matching public .torrent on preview, checked against the hash by the server.
        if(prior.uri.startsWith('magnet:')&&item.uri.startsWith('https:')&&item.magnet&&!prior.metadataUrl&&list.id!=='custom'&&!list.id.startsWith('user_')){
          prior.metadataUrl=item.uri
        }
        if(item.seeds!=null&&(prior.seeds??-1)<item.seeds)prior.seeds=item.seeds
        for(const f of ['stream','magnet','size','description','page'])if(!prior[f]&&item[f])prior[f]=item[f]
      }
    }
  }
  results=[...map.values()]
  if(page==='search')renderList()
}
async function runSources(names,seq,mode){
  const queue=[...names].filter(k=>!pipelines[k].pending&&!pipelines[k].queued)
  for(const k of queue)pipelines[k].queued=true
  const worker=async()=>{
    while(seq===searchSeq&&queue.length){
      const id=queue.shift()
      if(!pipelines[id])continue
      pipelines[id].queued=false
      await lookup(id,seq,mode)
    }
  }
  const flight=Array.from({length:Math.min(5,queue.length)},worker)
  if(page==='search')renderList()
  await Promise.all(flight)
}
async function lookup(name,seq=searchSeq,mode='first'){
  const p=pipelines[name]
  if(!p||p.pending||p.queued)return
  p.pending=true;p.err=''
  const index=mode==='next'?p.page+1:(mode==='retry'&&p.failedPage)||1
  p.failedPage=null
  const signal=lookupController.signal
  if(mode!=='first'&&page==='search')renderList()
  try{
    const ans=await api('search-one',{query,source:name,page:index,fresh:mode==='retry'},{signal})
    if(seq!==searchSeq)return
    if(ans.warnings?.length)p.err=ans.warnings.join(' · ')
    if(!p.err||ans.items.length){
      const old=index===1?[]:p.rows,keys=new Set(old.map(r=>r.uri))
      const additions=ans.items.filter(r=>!keys.has(r.uri))
      p.rows=old.concat(additions)
      p.more=ans.more&&additions.length>0
      p.page=index;p.cached=ans.cached;p.count=p.rows.length
    }
  }catch(e){if(seq===searchSeq)p.err=e.message}
  finally{
    if(seq===searchSeq){
      if(p.err)p.failedPage=index
      p.pending=false;combine()
    }
  }
}
async function search(q){
  q=q.trim()
  if(isDownloadInput(q))return newTask(q)
  source=$('#source')?.value||source
  query=q.slice(0,256);queryDraft=query;kind='all';searchLimit=80
  if($('#query'))$('#query').value=query
  lookupController?.abort()
  lookupController=new AbortController()
  const seq=++searchSeq
  const videoQuery=/纪录片|动画|科普|短片|电影|影片|影视|自然风光|太空/.test(query)
  let names=['builtin']
  if(query){
    const active=sites.filter(s=>s.enabled)
    if(source==='all')names.push(...active.map(s=>s.id))
    else if(source.startsWith('group_'))names=active.filter(s=>s.group===source.slice(6)).map(s=>s.id)
    else names=[source]
    if(videoQuery&&names.includes('archive')&&source!=='archive')names.splice(names.indexOf('archive')+1,0,'archive_video')
  }
  expanded=false
  pipelines=Object.fromEntries(names.map(k=>[k,{pending:false,rows:[],count:0,page:0}]))
  results=[]
  await runSources(names,seq,'first')
}
function searchTag(q){
  return search(q)
}
async function nextPage(){
  searchLimit+=80
  if(showing.length>searchLimit-80)return renderList()
  const seq=searchSeq,before=results.length
  await runSources(Object.keys(pipelines).filter(k=>pipelines[k].more),seq,'next')
  if(seq===searchSeq&&results.length>before)notify('新增 '+(results.length-before)+' 条结果')
}
function more(i){
  const r=showing[i]
  const external=/^https?:\/\//i.test(r.page)?`<a href="${esc(r.page)}" target="_blank" rel="noopener noreferrer">查看来源页面 ↗</a>`:''
  popup(r.title,`<p class="muted">${esc(r.origins?.join(' · ')||r.source)} · ${size(r.size)} ${r.seeds!=null?' · '+r.seeds+' 人做种':''}</p><p class="formhint">${esc(r.description)}</p>${external}<div class="footer">${btn('copy','link','复制磁链','outline',i)}${btn('useCloud','stream','云端解析','outline',i)}${btn('get','download','下载','primary',i)}</div>`)
  focusItem=r
}
// Only results from known built-in indexes qualify. A merged result may also
// contain a link contributed by a user-configured (possibly private) source.
function publicResult(item){
  return page==='search'&&Array.isArray(item.sourceIds)&&item.sourceIds.length>0&&
    item.sourceIds.every(id=>id==='builtin'||id==='archive_video'||
      sites.some(s=>s.id===id&&s.group!=='mine'&&!s.format&&!s.external))
}
const boostNotice='提前联系公共 Tracker，并尝试通过 iTorrents（HTTPS）获取文件列表。这些服务会收到资源哈希并看到你的 IP 地址。私有资源请勿开启。'
const boostDisabled='请先在「偏好设置」中允许自动补充公共 Tracker。'
function magnetOption(checked=false,batchMode=false){
  return `<label class="magnetOption">
    <input type="checkbox" id="publicMagnet" ${!config.extra?'disabled':checked?'checked':''}>
    <span><strong>增强寻源 · ${batchMode?'仅当本批磁链全部公开时开启':'仅限公开磁链'}</strong>
    <small>${config.extra?boostNotice:boostDisabled}</small></span></label>`
}
function allowBoost(){
  return !!config.extra&&$('#publicMagnet')?.checked===true
}
function newTask(value=''){
  popup('新建下载任务',`<form id="addForm">
    <label>磁力链接、BT 哈希或种子网址，每行一个<textarea maxlength="256000" rows="4" id="uri" required placeholder="可粘贴带说明的磁链、哈希或封装磁链的迅雷链接">${esc(value)}</textarea></label>
    ${btn('pick','file','选择或拖入 .torrent 文件 · 支持多选','dropzone')}
    <p class="formhint">保存到 ${esc(config.folder)}</p>
    ${magnetOption()}
    <div class="note">单个种子可先选择文件，批量添加会下载所含全部文件。BT 传输会向同一资源的节点共享已有分片，完成后自动停止。请仅获取和分享有权使用的内容。</div>
    <div class="footer">${btn('close','','取消','outline')}<button class="primary">${ico('download')} 添加任务</button></div></form>`)
  updateMagnetOption(value)
  $('#uri').focus()
}
function updateMagnetOption(value){
  // Consent applies to the displayed input only. Replacing a public magnet
  // with a different link must never silently opt the new task in.
  const field=$('#publicMagnet'),label=field.closest('label'),text=value.trim()
  field.checked=false
  label.hidden=/[\r\n]/.test(text)||/^https?:\/\//i.test(text)
}
function addResult(out,brief=false){
  if(!out.duplicate)return brief?'已加入':'已加入下载列表'
  if(out.recovered)return brief?'已修复':out.paused?'已修复原任务，点「继续」校验已有文件':'已修复原任务，将在原目录校验已有文件'
  if(!out.supplemented)return brief?'已有任务':'任务已存在，没有新的来源。可在「详情」中调整文件选择'
  const changes=[]
  if(out.metadataAdded)changes.push('已补全文件列表')
  if(out.sourcesAdded>0)changes.push('新增 '+out.sourcesAdded+' 个来源')
  const message=changes.join('，')||'已更新寻源设置'
  if(brief)return message
  return '原任务'+message+(out.paused?'，点「继续」恢复下载':out.done?'，已完成的文件会保留':'')
}
async function added(request){
  const serial=activeModal,out=await request
  if(serial!==activeModal)return refresh()
  taskFilter=''
  await refresh()
  if(serial!==activeModal)return
  route('download')
  const row=$('#taskList')._rows?.get(out.id)
  if(row){
    row.scrollIntoView({block:'nearest'})
    row.classList.add('located')
    setTimeout(()=>row.classList.remove('located'),4200)
  }
  notify(addResult(out))
}
async function prepare(item){
  const isFile=item instanceof File
  if(isFile&&item.size>16*1024*1024)throw Error('种子文件不能超过 16 MB')
  popup('读取种子信息',`<div class="flex"><span class="load"></span><span class="cut">${esc(isFile?item.name:item.title||'正在读取文件列表…')}</span></div><div class="footer">${btn('close','','取消','outline')}</div>`)
  const opening=activeModal
  try{
    const info=await api(isFile?'prepare-file':'prepare',isFile?item:{uri:item.metadataUrl||item.uri,fallback:item.magnet||''})
    if(opening!==activeModal)return
    if(!info.files.length){
      popup(info.name,`<p class="note">只有磁力链接可用。取得文件列表后，可在任务详情中调整下载范围。</p>${magnetOption(!info.private&&publicResult(item))}<div class="footer">${btn('close','','取消','outline')}${btn('commitOnly','download','添加磁链','primary',info.draft)}</div>`)
    }else showPicker(info,true)
  }catch(e){
    if(opening!==activeModal)return
    popup('未能读取种子',`<p class="warning">${esc(e.message)}</p><div class="footer">${btn('close','','关闭','outline')}${btn('tryPrepare','retry','重试','primary')}</div>`)
    focusItem=item
  }
}
function magnetInput(item){
  return !(item instanceof File)&&!/^https?:\/\//i.test(item.uri)
}
async function batchInput(inputs,publicMagnet=false){
  if(downloading)throw Error('已有一组任务正在添加，请稍候')
  if(!inputs.length)throw Error('请填写磁力链接或导入种子')
  if(inputs.length>30)throw Error('每次最多添加 30 个任务，请分批操作')
  if(inputs.length===1){
    const item=inputs[0]
    if(!magnetInput(item))return prepare(item)
    return added(api('add',{uri:item.uri,publicMagnet}))
  }
  batch=inputs
  const lines=inputs.map((x,i)=>`<div class="batchRow"><small>${i+1}.</small><span class="cut">${esc(x.name||x.uri)}</span><small id="b${i}">待添加</small></div>`).join('')
  popup('批量添加 '+inputs.length+' 个任务',`<div id="batchInfo" class="note">将下载这些任务中的全部文件。重复任务自动合并来源，不会重复下载。</div><div class="files">${lines}</div>${inputs.some(magnetInput)?magnetOption(false,true):''}<div class="footer" id="batchFoot">${btn('close','','取消','outline')}${btn('batchGo','download','全部添加','primary')}</div>`,'wide')
}
async function addBatch(){
  if(downloading)return
  downloading=true
  const list=batch,opened=activeModal,publicMagnet=allowBoost()
  if($('#publicMagnet'))$('#publicMagnet').disabled=true
  let cursor=0,count=0,duplicates=0,updated=0
  const failures=[]
  $('#batchInfo').textContent='正在添加任务。关闭此窗口将取消尚未开始的项目。'
  $('#batchFoot').innerHTML=btn('close','','停止添加','outline')
  async function worker(){
    while(cursor<list.length&&opened===activeModal){
      const idx=cursor++,item=list[idx],slot=$('#b'+idx),file=item instanceof File
      slot.textContent='读取中'
      try{
        if(file&&item.size>16*1024*1024)throw Error('文件超过 16 MB')
        const out=await api(file?'upload':'add',file?item:{uri:item.uri,publicMagnet:publicMagnet&&magnetInput(item)})
        if(out.duplicate&&out.supplemented)updated++
        else if(out.duplicate)duplicates++
        else count++
        slot.textContent=addResult(out,true)
      }catch(e){slot.className='danger';slot.textContent=e.message;failures.push(item)}
    }
  }
  try{await Promise.all([worker(),worker(),worker()])}finally{downloading=false}
  await refresh()
  if(opened!==activeModal)return
  batch=failures
  $('#batchInfo').textContent=`新增 ${count} 个，更新 ${updated} 个，未变化 ${duplicates} 个，失败 ${failures.length} 个。`
  $('#batchFoot').innerHTML=(failures.length?btn('batchRetry','retry','重试失败项','outline'):'')+btn('showDownloads','list','查看下载','primary')
}
function submitText(value){
  const rows=[...new Set(value.split(/\r?\n/).map(s=>s.trim()).filter(Boolean))]
  return batchInput(rows.map(uri=>({uri})),rows.length===1&&allowBoost())
}
function seconds(n){
  n=Math.max(0,Math.floor(n||0))
  if(n<60)return n+' 秒'
  if(n<3600)return Math.floor(n/60)+' 分 '+n%60+' 秒'
  return Math.floor(n/3600)+' 小时 '+Math.floor(n/60)%60+' 分'
}
function clockTime(n){
  n=Math.max(0,Math.floor(n)||0)
  return [Math.floor(n/3600),Math.floor(n/60)%60,n%60].slice(n<3600?1:0).map(v=>String(v).padStart(2,'0')).join(':')
}
function downloads(){
  const filters={all:'全部',active:'进行中',waiting:'待寻源',paused:'已暂停',error:'异常',done:'已完成'}
  view.innerHTML='<div class="head manage">'+tabs(filters,tab,'tab')+'<div class="space"></div>'+
    '<input id="taskFilter" type="search" maxlength="64000" autocomplete="off" placeholder="任务名或哈希  Ctrl+F" aria-label="按任务名或哈希筛选" value="'+esc(taskFilter)+'">'+
    btn('folder','folder','下载目录','outline')+'</div><div class="transferBar" id="transfer"></div><div class="panel" id="taskList"></div><div id="network" class="formhint"></div>'
  renderTasks()
}
function isActive(j){return !['done','paused','error'].includes(j.state)}
function waitingForSources(j){
  return isActive(j)&&j.state!=='checking'&&(!j.meta||j.state==='waiting'||!j.down&&j.stalled>=30)
}
function filterTasks(tasks,category,query){
  const value=query.trim().toLowerCase()
  const hash=value.replace(/%3a/g,':').match(/urn:bt(?:ih:([\da-f]{40})|mh:1220([\da-f]{64}))/)
  const needle=hash?(hash[1]||hash[2]):value
  return tasks.filter(j=>{
    const matches=category==='active'?isActive(j):category==='waiting'?waitingForSources(j):category==='all'||category===j.state
    if(!matches)return false
    return !needle||j.name.toLowerCase().includes(needle)||j.id.toLowerCase().includes(needle)
  })
}
// Reconcile by task ID. A speed tick in one row must not destroy buttons in
// other rows or move keyboard focus, even when the queue is long.
function renderRows(list,rows,hasTasks){
  if(list.querySelector(':active'))return
  const existing=list._rows??=new Map()
  if(!rows.length){
    const state=hasTasks?'filtered':'empty'
    if(list._empty!==state){
      list.innerHTML=empty('download',!hasTasks?'还没有下载任务':'没有匹配的任务',!hasTasks?'支持批量磁力链接、BT 哈希和本地种子文件。':'可切换分类或清空筛选。',!hasTasks?btn('new','plus','新建任务','primary'):btn('clearFilter','close','显示全部','outline'))
      list._empty=state
      existing.clear()
    }
    return
  }
  if(list._empty){list.replaceChildren();list._empty=''}
  const visible=new Set(rows.map(j=>j.id))
  for(const [id,row] of existing)if(!visible.has(id)){row.remove();existing.delete(id)}
  let cursor=list.firstElementChild
  for(const task of rows){
    let row=existing.get(task.id)
    if(!row){
      row=document.createElement('div')
      row.className='job'
      row.innerHTML='<div class="metrics"></div><div class="flex"><span class="diagnosis"></span><div class="btns"></div></div>'
      existing.set(task.id,row)
    }
    job(task,row)
    if(cursor!==row)list.insertBefore(row,cursor)
    cursor=row.nextElementSibling
  }
}
function renderTasks(){
  const list=$('#taskList')
  if(!list)return
  const tasks=jobState.tasks,rows=filterTasks(tasks,tab,taskFilter)
  renderRows(list,rows,tasks.length>0)
  const active=tasks.filter(isActive),paused=tasks.filter(t=>t.state==='paused'&&!(t.meta&&t.needsSelection))
  const waiting=active.filter(waitingForSources).length,errors=tasks.filter(j=>j.state==='error').length
  const visible=tab!=='all'||taskFilter.trim()?'<span>匹配 <b>'+rows.length+' / '+tasks.length+'</b></span>':''
  const bar=tasks.length?'<div class="numbers">'+visible+'<span>进行中 <b>'+active.length+'</b></span><span>待寻源 <b>'+waiting+'</b></span>'+
    (errors?'<span class="danger">异常 <b>'+errors+'</b></span>':'')+'<span>已完成 <b>'+tasks.filter(t=>t.state==='done').length+'</b></span></div><div class="space"></div>'+
    (active.length?btn('bulkPause','pause','全部暂停','outline','','暂停整个队列中的 '+active.length+' 个进行中任务'):'')+
    (paused.length?btn('bulkResume','play','全部继续','soft','','继续整个队列中的 '+paused.length+' 个暂停任务'):''):''
  const t=$('#transfer')
  if(t._last!==bar&&!t.querySelector(':active')&&!t.querySelector(':disabled')){t.innerHTML=bar;t._last=bar}
  $('#network').textContent=jobState.port?'DHT 节点 '+jobState.nodes+'　·　BT 端口 '+jobState.port+'　·　下载完成后停止做种':'添加首个任务后启动 BT 引擎'
}
function reason(j){
  if(j.unavailable)return '续传记录无法读取，可重新导入相同哈希的磁链或种子。'
  if(j.needsSelection&&j.meta)return '磁链选择的文件不存在，请重新勾选文件并应用选择，然后点「继续」。'
  if(j.state==='error')return '请检查目录和可用空间后重试'
  if(j.state==='paused')return !j.meta&&j.publicMagnet&&config.extra?'已暂停，继续后会使用增强寻源':'任务已暂停'
  if(j.state==='done')return j.partial?'选中的文件已保存':'文件已保存'
  if(j.state==='checking')return '正在校验本机分片'
  const retry=j.retryIn!=null&&j.stalled>=10?' · '+seconds(j.retryIn)+'后自动找源':''
  if(j.diagnosis)return j.diagnosis+retry
  if(!j.meta)return '正在获取文件列表'+retry
  if(!j.peers&&!j.down)return '暂无可传输的节点'+retry
  if(j.stalled>=30&&!j.down)return '已有 '+seconds(j.stalled)+' 没有进度'+retry
  return (j.eta?'预计还需 '+seconds(j.eta):'正在连接')+(j.copies>=0?' · 可用副本 '+j.copies:'')
}
function sourceStats(j){
  return `<div class="sourceStats">
    ${!j.meta&&j.publicMagnet&&config.extra?'<b>已增强寻源</b>':''}
    <span>Tracker ${esc(j.trackerCount??0)} 个（响应 ${esc(j.trackerOK??0)}，失败 ${esc(j.trackerFailed??0)}）</span>
    <span>HTTP 镜像 ${esc(j.webSeedCount??0)}</span>
    ${j.metadataStatus?'<span>'+esc(j.metadataStatus)+'</span>':''}
  </div>`
}
function findSources(j){
  if(!j.meta&&!j.publicMagnet)return btn('askBoost','retry','增强寻源','soft',j.id)
  return btn('refresh','retry','重新寻源','soft',j.id,'重新查找节点，刷新间隔至少 30 秒')
}
function job(j,row){
  const id=j.id,done=j.state==='done'
  const progress=done?'100':Math.min(99.9,(j.progress||0)*100).toFixed(1)
  const info=done?'文件校验完成':isActive(j)?size(j.down,true)+'　·　'+j.seeds+' 做种 / '+j.peers+' 连接':''
  const p=Object.keys(positions).reverse().find(k=>k.startsWith(id+'/'))
  const play=p?btn('continuePlay','play','续播 '+clockTime(positions[p]),'soft',p):btn('playJob','play','播放','soft',id)
  const waiting=waitingForSources(j)
  const stats=`<div class="titleline">${ico('file')}<strong class="cut" title="${esc(j.name)}">${esc(j.name)}</strong><div class="space"></div>${j.partial?'<span class="badge subset">部分文件</span>':''}<span class="badge ${j.state}">${states[j.state]}</span></div>
    <div class="flex"><b>${progress}%</b><span>${j.received?size(j.received):'0 B'} / ${size(j.size)}</span><span>${info}</span></div>
    <div class="line"><i style="width:${progress}%"></i></div>
    ${j.error?'<div class="warning">'+esc(j.error)+'</div>':''}
    ${waiting?sourceStats(j):''}`
  let actions=''
  if(j.unavailable)actions=btn('recoverJob','retry','修复任务','soft',id)
  else if(j.meta&&j.needsSelection)actions=btn('details','list','重新选文件','soft',id)
  else{
    if(waiting)actions+=findSources(j)
    if(j.state==='error')actions+=btn('resume','retry','重试','soft',id)
    else if(j.state==='paused')actions+=btn('resume','play','继续','outline',id)
    else if(!done)actions+=btn('pause','pause','暂停','outline',id)
    if(j.meta&&j.state!=='error')actions+=play
    actions+=btn('details','list','详情','outline',id)+btn('open','folder','','icon',id,'打开文件夹')
  }
  actions+=btn('remove','trash','','icon danger',id,'移除任务')
  const diagnosis=reason(j)
  if(!row)return stats+esc(diagnosis)+actions
  if(row._stats!==stats){row.firstElementChild.innerHTML=stats;row._stats=stats}
  if(row._reason!==diagnosis){row.querySelector('.diagnosis').textContent=diagnosis;row._reason=diagnosis}
  if(row._actions!==actions){
    const controls=row.querySelector('.btns')
    if(controls.querySelector(':disabled'))return
    const old=controls.contains(document.activeElement)?document.activeElement.dataset:null
    controls.innerHTML=actions;row._actions=actions
    if(old){
      const buttons=Array.from(controls.querySelectorAll('button'))
      const target=buttons.find(x=>x.dataset.act===old.act&&x.dataset.id===old.id)||
        buttons.find(x=>['pause','resume'].includes(x.dataset.act))||buttons.find(x=>x.dataset.act==='details')
      target?.focus({preventScroll:true})
    }
  }
}
function liveStats(j){
  const hint=!j.meta?'可导入同一资源的 .torrent 文件。':!detail.files.some(f=>f.media)?'未发现可直接播放的音视频。':j.state==='waiting'&&!detail.private?'可添加同一资源的 HTTP 镜像。':''
  return `<div class="detailstats"><span>已知节点 <b>${j.known}</b></span><span>已连接 <b>${j.peers}</b></span><span>做种 <b>${j.seeds}</b></span></div>
    ${sourceStats(j)}
    <div class="note">${esc(reason(j))}${j.retries?' · 已自动找源 '+j.retries+' 次':''}${hint?'<br>'+hint:''}</div>`
}
async function details(id,autoplay=false,resumeIndex=null){
  const j=jobState.tasks.find(x=>x.id===id)
  if(!j)throw Error('找不到此任务，请刷新')
  const serial=activeModal
  const d=await api('files',{id})
  if(serial!==activeModal||page!=='download')return
  detail={...d,id,name:j.name}
  const media=d.files.filter(f=>f.media&&(f.priority||f.received===f.size))
  if(resumeIndex!=null&&media.some(f=>f.i===resumeIndex))return localPlay(resumeIndex)
  if(autoplay&&media.length===1&&j.state!=='paused')return localPlay(media[0].i)
  showPicker(detail,false)
}
function showPicker(info,preview){
  info.files.sort((a,b)=>Number(b.media)-Number(a.media))
  const j=jobState.tasks.find(x=>x.id===info.id)
  const intro=preview?`<div class="detailstats"><span>共 ${info.files.length} 个文件</span><span>HTTP 镜像 ${info.mirrors}</span><span>${info.private?'私有种子':'公开种子'}</span><span>磁盘可用 ${size(jobState.free)}</span></div>`:`<div id="liveStats">${liveStats(j)}</div>`
  const buttons=preview?btn('close','','取消','outline')+btn('saveChoice','download','开始下载','primary'):
    btn('copyJob','link','复制磁链','outline')+
    (j.meta&&!j.needsSelection?btn('recheck','','校验文件','outline',j.id):'')+
    (j.meta&&!info.private?btn('seed','','添加镜像','outline',j.id):'')+
    (!j.meta&&!j.publicMagnet&&isActive(j)?btn('refresh','retry','刷新已有来源','outline',j.id):'')+
    (j.meta&&j.needsSelection?'':j.state==='done'?btn('open','folder','打开目录','primary',j.id):isActive(j)?findSources(j):j.state==='error'?btn('resume','retry','重试','primary',j.id):btn('resume','play','继续','primary',j.id))
  const tools=info.files.length?`<div class="picktools">${btn('pickAll','','全选','outline')}${btn('pickNone','','清空','outline')}${info.files.some(f=>f.media)?btn('pickMedia','video','仅音视频','soft'):''}<input id="fileFilter" type="search" placeholder="筛选文件名" aria-label="筛选文件名"></div><div class="files" id="fileList"></div><div class="flex pickBottom"><b id="subtotal"></b><div class="space"></div>${!preview?btn('saveChoice','','应用选择','primary'):''}</div>`:''
  popup(preview?'选择下载文件':info.name,`${intro}${preview?'<h3 class="pickTitle">'+esc(info.name)+'</h3>':''}${tools}<p class="formhint" style="overflow-wrap:anywhere">保存到 ${esc(info.folder||config.folder)}</p>${preview?'<p class="formhint">下载时会共享已有分片，下载完成后停止做种。</p>':''}<div class="footer">${buttons}</div>`,'wide')
  const selected=new Set(info.files.filter(f=>f.priority!==0).map(f=>f.i))
  choice={info,preview,selected,initial:new Set(selected),limit:100,last:Date.now(),wasDone:j?.state==='done'}
  showFiles()
}
async function refreshFiles(j){
  const current=choice
  if(!current||current.preview||!current.info.files.length||current.updating)return
  const done=j.state==='done'
  if(done&&current.wasDone||!done&&Date.now()-current.last<4300)return
  if(current.info.files.length>2500&&!done)return
  current.updating=true
  current.last=Date.now()
  try{
    const now=await api('files',{id:j.id})
    if(current!==choice||!$('#fileList'))return
    current.wasDone=done
    detail.trackers=now.trackers
    detail.webseeds=now.webseeds
    const index=new Map(now.files.map(f=>[f.i,f]))
    let changed=false
    for(const f of current.info.files){
      const data=index.get(f.i)
      if(data&&data.received!==f.received){changed=true;f.received=data.received}
    }
    if(changed&&!$('#fileList').contains(document.activeElement)){
      const scroll=$('#fileList').scrollTop
      showFiles();$('#fileList').scrollTop=scroll
    }
  }catch{}finally{current.updating=false}
}
function updateSubtotal(){
  if(!choice||!$('#subtotal'))return
  const {info,selected,initial,preview}=choice
  const bytes=info.files.reduce((sum,f)=>sum+(selected.has(f.i)?f.size:0),0)
  const el=$('#subtotal')
  el.textContent='已选 '+selected.size+' / '+info.files.length+' 个，共 '+size(bytes)
  el.className=preview&&jobState.free>0&&bytes>jobState.free?'danger':''
  if(el.className)el.textContent+=' · 可用空间可能不足'
  const changed=initial.size!==selected.size||[...selected].some(i=>!initial.has(i))
  const save=modal.querySelector('[data-act=saveChoice]')
  if(save)save.disabled=!selected.size||(!preview&&!changed)
}
function showFiles(){
  if(!choice||!$('#fileList'))return
  const {info,preview,selected,limit}=choice
  const q=$('#fileFilter').value.toLowerCase().trim()
  const all=info.files.filter(f=>f.name.toLowerCase().includes(q))
  let html=all.slice(0,limit).map(f=>{
    const ready=f.received>=f.size
    const desc=size(f.size)+(preview?'':f.priority===0&&!ready?' · 已跳过':' · '+(f.size?Math.min(100,100*f.received/f.size).toFixed(1):0)+'%')
    const tools=preview?'':((!ready&&f.priority>0&&info.files.length>1?btn('priority','up',f.priority===7?'取消优先':'优先','outline',f.i):'')+(f.media&&(f.priority||ready)?btn('local','play','播放','soft',f.i):''))
    return `<div class="file"><label class="fileCheck"><input type="checkbox" class="fileBox" data-index="${f.i}" ${selected.has(f.i)?'checked':''}>${ico(f.media?'video':'file')}<span class="copy"><strong title="${esc(f.name)}">${esc(f.name)}</strong><small>${desc}</small></span></label>${tools}</div>`
  }).join('')
  if(all.length>limit)html+=btn('moreFiles','down','显示更多文件','outline')
  $('#fileList').innerHTML=html||'<p class="formhint">没有匹配的文件</p>'
  updateSubtotal()
}
async function saveChoice(){
  const {info,preview,selected}=choice
  const indices=Array.from(selected)
  if(!indices.length)throw Error('请至少选择一个文件')
  if(preview)return added(api('commit',{draft:info.draft,selected:indices}))
  return operate(info.id,'select',indices)
}
function localPlay(i){
  const f=detail.files.find(x=>x.i===Number(i))
  const j=jobState.tasks.find(x=>x.id===detail.id)
  if(!f)throw Error('文件已变更，请重新选择')
  if(f.priority===0&&f.received<f.size)throw Error('请勾选该文件并应用选择')
  if(j?.state==='paused'&&f.received<f.size)throw Error('请先继续下载')
  player('/media/'+detail.id+'/'+i,f.name,true)
}
async function operate(id,op,link=''){
  const serial=activeModal
  const ans=await api('act',{id,op,link})
  if(op==='remove')for(const k in positions)if(k.startsWith(id+'/'))delete positions[k]
  if(serial===activeModal){
    if(modal.open)closeModal()
    notify(ans.message)
  }
  await refresh()
}
async function bulk(pause){
  const rows=jobState.tasks.filter(t=>pause?isActive(t):t.state==='paused'&&!(t.meta&&t.needsSelection))
  let success=0
  for(const j of rows){
    try{await api('act',{id:j.id,op:pause?'pause':'resume'});success++}catch{}
  }
  await refresh()
  notify((pause?'已暂停 ':'已继续 ')+success+' 个任务'+(success<rows.length?'，有 '+(rows.length-success)+' 个未完成操作':''))
}
function player(url,name,local=false){
  if(!local&&!/^https?:\/\//i.test(url))throw Error('地址无效')
  const key=local?url.slice('/media/'.length):null
  const startAt=config.remember&&key?Number(positions[key]||0):0
  popup(name,`<video controls autoplay playsinline preload="auto"></video>
    <div class="playerInfo"><span id="playState">正在缓冲…</span><span id="buffered"></span></div>
    <div class="footer playtools">
      <select id="speed" class="sort" aria-label="播放速度">${[.5,.75,1,1.25,1.5,1.75,2].map(n=>`<option value="${n}" ${n===1?'selected':''}>${n} 倍速</option>`).join('')}</select>
      ${btn('loadSubs','file','外挂字幕','outline')}${startAt?btn('beginning','','从头播放','outline'):''}<div class="space"></div>
      ${btn('retryVideo','retry','重新加载','outline')}${btn('copyUrl','link','复制地址','outline')}
    </div>`,'player')
  const v=$('video'),status=$('#playState'),buffer=$('#buffered')
  let last=-1,resumable=false,restored=false
  v.savePos=()=>{
    if(!key||!config.remember||!resumable||!Number.isFinite(v.duration)||!v.duration||v.seeking)return
    const time=v.ended?0:Math.min(v.duration,v.currentTime)
    if(Math.abs(time-last)<.05)return
    last=time
    const [id,index]=key.split('/')
    delete positions[key]
    if(time>=3&&v.duration-time>=2)positions[key]=time
    api('position',{id,index:Number(index),time,duration:v.duration},{keepalive:true}).catch(()=>{})
  }
  v.onloadedmetadata=()=>{
    if(!restored&&startAt>=3&&startAt<v.duration-1){
      v.currentTime=startAt;status.textContent='已续播至 '+clockTime(startAt)
    }
    restored=true
  }
  v.ontimeupdate=()=>{
    const t=v.currentTime
    if(t>=.5)resumable=true
    if(Math.abs(t-last)>=10)v.savePos?.()
    let ready=0
    for(let i=0;i<v.buffered.length;i++){
      if(t>=v.buffered.start(i)&&t<v.buffered.end(i))ready=v.buffered.end(i)-t
    }
    buffer.textContent=ready>.5?'已缓冲 '+seconds(ready):''
  }
  v.onpause=v.onended=()=>v.savePos?.()
  v.onwaiting=()=>status.textContent=local?'正在等待播放位置的分片…':'正在缓冲远程视频…'
  v.onplaying=()=>status.textContent=local?'本机播放 · 已优先获取播放位置附近的分片':'远程播放'
  v.oncanplay=()=>{if(v.paused)status.textContent='已就绪，点击播放按钮开始。'}
  v.onerror=()=>status.textContent='暂时无法播放。请检查节点、网络和编码格式，或复制地址到支持该格式的播放器。'
  v.src=url
}
async function subtitles(file){
  const video=$('video')
  if(!video||!file)return
  if(file.size>4*1024*1024)throw Error('请选择小于 4 MB 的 SRT 或 WebVTT 字幕')
  const buf=await file.arrayBuffer()
  let text
  try{text=new TextDecoder('utf-8',{fatal:true}).decode(buf)}
  catch{text=new TextDecoder('gb18030').decode(buf)}
  if(video!==$('video'))return
  const time=s=>s.replace(',','.').split(':').reduce((n,x)=>n*60+Number(x),0)
  const cues=[]
  for(const entry of text.replace(/\r\n?/g,'\n').trim().split(/\n[ \t]*\n/)){
    const parts=entry.split('\n'),line=parts.findIndex(s=>s.includes('-->'))
    if(line<0||parts.length<=line+1)continue
    const m=parts[line].match(/^\s*((?:\d+:)?\d\d:\d\d[.,]\d{1,3})\s+-->\s+((?:\d+:)?\d\d:\d\d[.,]\d{1,3})/)
    if(!m||time(m[2])<=time(m[1]))continue
    cues.push(new VTTCue(time(m[1]),time(m[2]),parts.slice(line+1).join('\n')))
  }
  if(!cues.length)throw Error('找不到有效时间轴，请选择 SRT 或 WebVTT 字幕')
  const track=video.subs||(video.subs=video.addTextTrack('subtitles','本地字幕','zh'))
  track.mode='showing'
  for(const c of Array.from(track.cues||[]))track.removeCue(c)
  for(const c of cues)track.addCue(c)
  notify('已载入 '+cues.length+' 条字幕')
}
function cloudPage(){
  view.innerHTML=`<div class="panel cloudbox section"><h2>直链播放</h2><p>粘贴可直接访问的音视频地址。支持系统可解码的 MP4、WebM、MP3 等格式。</p><form id="urlForm" class="cloudline"><input type="url" required class="field" id="mediaUrl" aria-label="音视频地址" placeholder="https://…/video.mp4"><button class="primary">${ico('play')}立即播放</button></form></div>
  <div class="panel cloudbox section"><div class="flex"><h2>磁力云播</h2><span class="badge">Real-Debrid</span><div class="space"></div>${btn('settings','settings',config.token?'管理令牌':'设置令牌','outline')}</div>
  <p>使用你自己的 Real-Debrid 账户，可能需要付费会员。只会向服务商提交资源哈希。云端将选择最大的一个视频，准备完成后可播放。</p>
  <form id="rdForm" class="cloudline"><input required class="field" id="rdUri" aria-label="磁力链接" placeholder="magnet:?xt=urn:btih:…"><button class="primary">${ico('stream')}提交到云端</button></form>
  <div id="cloudResult"></div></div><div class="note">无需云端账号也可以播放。通过资源搜索页的“云播”打开公开直链，或在下载管理中选择“播放”边下边看。</div>`
  renderCloud()
}
function renderCloud(){
  const el=$('#cloudResult')
  if(!el||!cloudTask)return
  const c=cloudTask
  el.innerHTML=`<div class="note"><strong class="cut">${esc(c.name||'云端任务')}</strong><p>${esc(c.message)} · ${c.progress||0}%</p><div class="line"><i style="width:${c.progress||0}%"></i></div><div class="footer">${c.state==='ready'?btn('rdPlay','play','播放','soft'):c.state==='error'?btn('rdCheck','retry','重试查询','outline'):''}${btn('rdClear','','停止跟踪','outline')}</div><small>关闭本程序或停止跟踪会结束查询，云端任务仍在服务商账户中。</small></div>`
}
async function checkRD(c){
  if(cloudTask!==c)return
  try{
    Object.assign(c,await api('poll',{id:c.id}))
    if(c.state==='waiting')setTimeout(()=>checkRD(c),6500)
    if(c.state==='ready')notify('云端视频已就绪，请前往云播放')
  }catch(e){c.state='error';c.message=e.message}
  renderCloud()
}
async function submitRD(uri){
  if(!config.token)throw Error('请先在设置中填写 Real-Debrid 令牌')
  if(cloudTask?.state==='waiting')throw Error('正在跟踪另一项云端任务，请先停止跟踪')
  const out=await api('cloud',{uri})
  cloudTask={...out,state:'waiting',message:'已提交，等待云端响应'}
  const task=cloudTask
  renderCloud();setTimeout(()=>checkRD(task),5000)
}
function settings(){
  const field=(label,k,attr='',value=config[k])=>`<label>${label}<input ${attr} class="field" name="${k}" value="${esc(value)}"></label>`
  const secret=(label,k)=>field(label,k,'type="password" autocomplete="new-password" placeholder="'+(config[k]?'已保存，留空保持原值':'选填')+'"','')+(config[k]?'<label class="check"><input name="clear'+k+'" type="checkbox">清除已保存的'+label+'</label>':'')
  view.innerHTML=`<form id="settingsForm">
  <div class="panel settings"><h2>${ico('download')}下载与网络</h2>${field('下载目录 · 仅对新任务生效','folder','required')}
  <div class="grid">${field('下载限速（KiB/s）','down','type="number" min="0" max="2000000" required')}${field('上传限速（KiB/s）','up','type="number" min="0" max="2000000" required')}${field('最大连接数','connections','type="number" min="50" max="2000" required')}</div>
  <p>限速填 0 表示不限速。BT 传输会向连接的节点公开网络地址，并共享已下载分片，下载完成后自动停止。</p>
  <label class="check"><input name="extra" type="checkbox" ${config.extra?'checked':''}>取得公开种子信息后自动补充公共 Tracker，允许为公开磁链开启增强寻源</label>
  <label class="check"><input name="autoRetry" type="checkbox" ${config.autoRetry?'checked':''}>无进度时自动重新查找来源</label>
  <label class="check"><input name="remember" type="checkbox" ${config.remember?'checked':''}>记住本机任务的播放进度，关闭并保存将清空记录</label>
  <p>无进度时，自动查找间隔从 30 秒逐步延长至 30 分钟。私有种子不自动添加公共来源。关闭公共 Tracker 后，已添加的 Tracker 会保留。</p>
  <p>开启增强寻源后，${boostNotice}</p></div>
  <div class="panel settings"><h2>${ico('search')}搜索来源</h2><p>在左侧「磁力网站」里可切换站点、管理来源和添加更多接口。此处保留首选 Torznab，适合连接 Jackett 或 Prowlarr。</p>${field('Torznab 接口地址','url','type="url" placeholder="http://127.0.0.1:9696/1/api"')}${secret('API Key','key')}</div>
  <div class="panel settings"><h2>${ico('stream')}磁力云播</h2><p>仅在主动提交时使用 Real-Debrid。账户需具备相关权限。<a href="https://real-debrid.com/apitoken" target="_blank" rel="noopener noreferrer">获取个人令牌 ↗</a></p>${secret('Real-Debrid 令牌','token')}<p>令牌和 API Key 通过 Windows 用户账户加密保存在本机。</p></div>
  <div class="flex"><button class="primary">保存设置</button>${btn('reloadConfig','','撤销修改','outline')}<div class="space"></div><small>磁涌 2.1.1 · Windows 客户端 · libtorrent ${esc(version)} · <a href="/licenses" target="_blank" rel="noopener">第三方许可</a></small></div></form>`
}
function applyData(data){updateSources(data);config=data.config;version=data.version;stars=data.favorites;positions=data.positions||{};if(data.warning)notify(data.warning)}
async function saveSettings(form){
  const f=new FormData(form),d=Object.fromEntries(f)
  for(const k of ['extra','autoRetry','remember'])d[k]=f.has(k)
  for(const k of ['key','token']){
    if(f.has('clear'+k))d[k]=''
    else if(!d[k])delete d[k]
  }
  applyData(await api('config',d));settings();notify('设置已保存')
}
async function copy(v){
  try{await navigator.clipboard.writeText(v);notify('已复制到剪贴板')}
  catch{popup('请手动复制','<textarea readonly rows="4">'+esc(v)+'</textarea>');$('dialog textarea').select()}
}
async function action(a,id){
  if(Object.hasOwn(pages,a))return route(a)
  const r=focusItem||showing[Number(id)]
  switch(a){
    case 'manageSites':return manager()
    case 'filterGroup':directoryGroup=id;return siteDirectory()
    case 'clearSiteFilter':directoryFilter='';directoryGroup='all';return siteDirectory()
    case 'siteWindow':return openSiteWindow(id)
    case 'pickSource':return pickSource(id)
    case 'enableAndPick':return pickSource(id,true)
    case 'toggleSite':{
      const row=sites.find(s=>s.id===id)
      if(!row)return
      await setSite(id,!row.enabled)
      notify(row.name+(row.enabled?' 已从聚合搜索移除':' 已加入聚合搜索'))
      return
    }
    case 'enableSites':
      for(const s of siteDraft)s.enabled=id==='default'?s.default:id==='yes'
      return siteRows()
    case 'switchGroup':{
      const rows=siteDraft.filter(s=>s.group===id),on=rows.some(s=>!s.enabled)
      for(const s of rows)s.enabled=on
      return siteRows()
    }
    case 'addSite':return addSite()
    case 'cancelSite':return $('#addSource').remove()
    case 'removeSite':siteDraft=siteDraft.filter(s=>s.id!==id);return siteRows()
    case 'saveSites':return saveSites()
    case 'expandSources':expanded=!expanded;return renderList()
    case 'retryErrors':return runSources(Object.keys(pipelines).filter(k=>pipelines[k].err),searchSeq,'retry')
    case 'new':return newTask()
    case 'close':return closeModal()
    case 'folder':await api('folder');return
    case 'kind':kind=id;return renderList()
    case 'tab':tab=id;return downloads()
    case 'tag':return searchTag(id)
    case 'retrySource':return lookup(id,searchSeq,'retry')
    case 'bulkPause':case 'bulkResume':return bulk(a==='bulkPause')
    case 'clearFilter':taskFilter='';tab='all';return downloads()
    case 'batchGo':return addBatch()
    case 'batchRetry':return batchInput(batch,allowBoost())
    case 'showDownloads':taskFilter='';return route('download')
    case 'tryPrepare':return prepare(focusItem)
    case 'commitOnly':return added(api('commit',{draft:id,publicMagnet:allowBoost()}))
    case 'saveChoice':return saveChoice()
    case 'pickAll':case 'pickNone':case 'pickMedia':
      choice.selected=new Set(choice.info.files.filter(f=>a==='pickAll'||a==='pickMedia'&&f.media).map(f=>f.i))
      return showFiles()
    case 'moreFiles':choice.limit+=100;return showFiles()
    case 'continuePlay':{
      const [task,file]=id.split('/')
      return details(task,false,Number(file))
    }
    case 'reset':return search('')
    case 'nextPage':return nextPage()
    case 'more':return more(id)
    case 'pick':return $('#upload').click()
    case 'get':return prepare(r)
    case 'fav':stars=(await api('star',{item:r})).favorites;renderList();return notify(stars.some(x=>x.uri===r.uri)?'已收藏':'已取消收藏')
    case 'copy':return copy(r.magnet||(await api('magnet',{uri:r.uri})).magnet)
    case 'copyJob':return copy(detail.magnet)
    case 'copyUrl':return copy($('video').src)
    case 'loadSubs':return $('#subtitle').click()
    case 'beginning':$('video').currentTime=0;return $('video').play()
    case 'retryVideo':{
      const v=$('video'),time=v.currentTime
      v.savePos?.()
      v.addEventListener('loadedmetadata',()=>{if(time>0&&time<v.duration)v.currentTime=time},{once:true})
      v.load();return v.play()
    }
    case 'direct':return player(r.stream||(await api('resolve',{uri:r.uri})).url,r.title)
    case 'playJob':case 'details':return details(id,a==='playJob')
    case 'local':return localPlay(id)
    case 'priority':return operate(detail.id,'priority',id)
    case 'recoverJob':{
      const j=jobState.tasks.find(t=>t.id===id)
      if(!j?.unavailable)throw Error('任务状态已变化，请刷新后重试')
      return popup('修复下载任务',`<h3 class="pickTitle">${esc(j.name)}</h3><p class="formhint">资源哈希 <code>${esc(j.id)}</code></p>
        <p class="note">请重新导入同一哈希的种子或磁链。匹配后沿用原目录和文件选择，已有分片会重新校验。哈希不同会创建独立任务。私有资源请导入原站种子。</p>
        <div class="footer">${btn('close','','取消','outline')}${btn('new','link','粘贴磁链','outline')}${btn('pick','file','导入种子','primary')}</div>`)
    }
    case 'remove':return confirmAction('移除下载任务','将清除任务记录和续传信息，已下载的文件会留在原目录。','移除任务','removeOk',id,'danger outline')
    case 'removeOk':return operate(id,'remove')
    case 'askBoost':
      if(!config.extra)return confirmAction('增强寻源已关闭',boostDisabled,'前往设置','settings')
      return confirmAction('仅为公开磁链增强寻源',boostNotice,'确认是公开磁链，开启','boost',id)
    case 'seed':return popup('添加 HTTP 镜像',`<form id="seedForm" data-id="${id}"><label>Web Seed 地址<input required id="seedUrl" type="url" class="field" placeholder="https://…"></label><div class="note">单文件可填完全相同的文件直链。多文件种子请填以 / 结尾、包含种子根目录的上级地址。镜像需要支持分段读取。</div><div class="footer"><button class="primary">添加镜像</button></div></form>`)
    case 'pause':case 'resume':case 'open':case 'refresh':case 'recheck':case 'boost':return operate(id,a)
    case 'useCloud':route('stream');$('#rdUri').value=r.magnet||r.uri;return
    case 'rdPlay':return player(cloudTask.url,cloudTask.name)
    case 'rdClear':cloudTask=null;$('#cloudResult').innerHTML='';return
    case 'rdCheck':cloudTask.state='waiting';renderCloud();return checkRD(cloudTask)
    case 'reloadConfig':return settings()
    case 'quit':return confirmAction('退出磁涌','程序将保存进度后退出。最小化窗口可继续下载。','保存并退出','quitOk')
    case 'quitOk':
      await api('quit');stopped=true;closeModal()
      document.body.innerHTML=empty('quit','磁涌已退出','再次打开磁涌即可恢复任务。');return
  }
}
async function run(el,fn){
  if(el?.disabled)return
  if(el)el.disabled=true
  try{await fn()}catch(e){notify(e.message)}finally{
    if(el)el.disabled=false
    if(page==='download'&&el?.closest('#taskList,#transfer'))renderTasks()
  }
}
document.addEventListener('click',e=>{
  const b=e.target.closest('button[data-act]')
  if(b)run(b,()=>action(b.dataset.act,b.dataset.id))
})
document.addEventListener('submit',e=>{
  e.preventDefault()
  const f=e.target
  run(e.submitter,async()=>{
    switch(f.id){
      case 'searchForm':search($('#query').value).catch(e=>notify(e.message));return
      case 'addSource':return queueSite(f)
      case 'addForm':return submitText($('#uri').value)
      case 'urlForm':return player($('#mediaUrl').value.trim(),'直链播放')
      case 'seedForm':return operate(f.dataset.id,'seed',$('#seedUrl').value)
      case 'rdForm':return submitRD($('#rdUri').value.trim())
      case 'settingsForm':return saveSettings(f)
    }
  })
})
document.addEventListener('change',e=>{
  if(e.target.id==='siteType')siteHint()
  if(e.target.classList.contains('siteBox')){
    const s=siteDraft.find(t=>t.id===e.target.dataset.id)
    if(s)s.enabled=e.target.checked
    siteCounter()
  }
  if(e.target.id==='sort'){sort=e.target.value;renderList()}
  if(e.target.id==='source'){source=e.target.value;$('#quickSites').innerHTML=quickSites()}
  if(e.target.id==='speed'&&$('video'))$('video').playbackRate=Number(e.target.value)
  if(e.target.classList.contains('fileBox')&&choice){
    const i=Number(e.target.dataset.index)
    if(e.target.checked)choice.selected.add(i)
    else choice.selected.delete(i)
    updateSubtotal()
  }
  if(e.target.id==='subtitle'&&e.target.files.length){
    const f=e.target.files[0];e.target.value='';run(null,()=>subtitles(f))
  }
  if(e.target.id==='upload'&&e.target.files.length){
    const files=Array.from(e.target.files);e.target.value=''
    run(null,()=>batchInput(files))
  }
})
document.addEventListener('input',e=>{
  if(e.target.id==='uri')updateMagnetOption(e.target.value)
  if(e.target.id==='findSite'){directoryFilter=e.target.value;drawDirectory()}
  if(e.target.id==='taskFilter'){taskFilter=e.target.value;renderTasks()}
  if(e.target.id==='fileFilter'){choice.limit=100;showFiles()}
})
document.addEventListener('paste',e=>{
  if(e.target.id!=='query')return
  // A single-line search input would concatenate multiple pasted magnets.
  const text=e.clipboardData?.getData('text/plain')?.trim()
  if(text?.includes('\n')&&isDownloadInput(text)){
    e.preventDefault()
    newTask(text)
  }
})
document.addEventListener('keydown',e=>{
  if(stopped)return
  if(!modal.open&&page==='download'&&e.ctrlKey&&e.key.toLowerCase()==='f'){
    e.preventDefault()
    $('#taskFilter').focus()
    $('#taskFilter').select()
    return
  }
  if(!modal.open&&e.ctrlKey&&e.key.toLowerCase()==='k'){
    e.preventDefault()
    if(page!=='search')route('search')
    $('#query').select()
  }
  const v=$('video')
  if(!v||e.target.matches('input,textarea,select,video'))return
  if(['ArrowLeft','ArrowRight'].includes(e.key)&&Number.isFinite(v.duration)){
    e.preventDefault()
    v.currentTime=Math.max(0,Math.min(v.duration,v.currentTime+(e.key==='ArrowLeft'?-10:10)))
  }
})
window.chrome?.webview?.addEventListener('message',e=>{
  if(typeof e.data==='string'&&e.data.length<=64000&&/^magnet:\?/i.test(e.data))newTask(e.data)
})
window.addEventListener('pagehide',()=>$('video')?.savePos?.())
modal.addEventListener('cancel',e=>{e.preventDefault();closeModal()})
document.addEventListener('dragover',e=>{
  if(e.dataTransfer.types.includes('Files')){e.preventDefault();if(!modal.open)$('#drop').classList.add('show')}
})
document.addEventListener('dragleave',e=>{if(!e.relatedTarget)$('#drop')?.classList.remove('show')})
document.addEventListener('drop',e=>{
  e.preventDefault();$('#drop').classList.remove('show')
  const files=Array.from(e.dataTransfer.files)
  if($('video')&&/\.(srt|vtt)$/i.test(files[0]?.name))return run(null,()=>subtitles(files[0]))
  if(files.length&&files.every(f=>f.name.toLowerCase().endsWith('.torrent')))run(null,()=>batchInput(files))
  else notify('请拖入 .torrent 文件')
})
async function refresh(){
  if(stopped)return
  try{
    const serial=++refreshId
    const next=await api('state')
    if(stopped||serial!==refreshId)return
    jobState=next;failed=false
    const t=jobState.tasks,sum=k=>t.reduce((s,j)=>s+j[k],0)
    $('#rates').innerHTML='<span title="下载速度">'+ico('down')+size(sum('down'),true)+'</span><span title="上传速度">'+ico('up')+size(sum('up'),true)+'</span>'
    $('#usage').style.width=(jobState.total?100-jobState.free/jobState.total*100:0)+'%'
    $('#free').textContent='可用 '+size(jobState.free)+' / '+size(jobState.total)
    $('#jobs').textContent=t.length||''
    if(page==='download')renderTasks()
    const live=$('#liveStats')
    if(live&&detail){
      const j=t.find(x=>x.id===detail.id)
      if(j){
        if(j.meta&&!detail.files.length&&live.dataset.loaded!=='yes'){
          live.dataset.loaded='yes'
          details(j.id).catch(e=>notify(e.message))
        }else {live.innerHTML=liveStats(j);refreshFiles(j)}
      }
    }
  }catch(e){if(!failed&&!stopped){notify(e.message);failed=true}}
}
async function boot(){
  applyData(await api('init'));route('search')
  await Promise.all([refresh(),search('')])
  async function tick(){if(stopped)return;await refresh();setTimeout(tick,document.hidden?7500:jobState.tasks.some(isActive)?1400:3600)}
  setTimeout(tick,1700)
}
boot().catch(e=>notify(e.message))
