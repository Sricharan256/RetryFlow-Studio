import React,{useState,useEffect} from 'react'
import {createRoot} from 'react-dom/client'
const tasks=['Recovery','Failure','Words','SHA-256','Email']
const colors={Queued:'#8192ac',Running:'#3488ed',Retrying:'#d08a16',Completed:'#0aab85',Dead:'#dc5567',Cancelled:'#9995ad'}
const time=n=>new Date(n).toLocaleString()
async function send(url,body){
 const r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
 if(!r.ok) throw Error(await r.text())
 return r.json()
}
function Brand(){return <strong><i>↻</i> RetryFlow</strong>}
function Access({onDone}){
 const [mode,set]=useState('login'),[err,warn]=useState(''),[busy,lock]=useState(false)
 const otp=mode==='otp',reset=otp||mode==='reset',login=mode==='login'
 function change(m){warn('');set(m)}
 async function submit(e){
  e.preventDefault()
  const d=Object.fromEntries(new FormData(e.currentTarget))
  if(!login && d.password!==d.confirm)return warn('Passwords do not match.')
  if(new TextEncoder().encode(d.password).length>72)return warn('Use at most 72 bytes.')
  lock(true)
  try{const r=await send('/auth/'+mode,{name:d.name,password:d.password,key:d.key?.trim()});onDone(r.key)}
  catch(ex){warn(ex.message)}finally{lock(false)}
 }
 return <div className="access"><Brand/><form key={login?1:reset?2:3} onSubmit={submit}>
 <small>STUDIO / ACCOUNT</small><h1>{reset?'Reset password':login?'Welcome back':'Create account'}</h1>
 <p>{otp?'Enter your username and request a code for your verified address.':reset?'Use the private recovery key you saved when registering.':login?'Sign in to monitor your background jobs.':'Save the recovery key on the next screen.'}</p>
 <label>Username<input name="name" autoComplete="username" required pattern="[A-Za-z0-9_]{3,40}" placeholder="3–40 letters, digits or _"/></label>
 {reset&&<button type="button" onClick={()=>change(otp?'reset':'otp')}>{otp?'Use recovery key':'Use email OTP'}</button>}
 {otp&&<><button type="button" disabled={busy} onClick={async e=>{
 const name=e.currentTarget.form.elements.namedItem('name').value
 lock(true)
 try{await send('/auth/code',{name});warn('If linked, check your inbox. Code valid for 10 minutes. Resend after 60 seconds.')}
 catch(ex){warn(ex.message)}finally{lock(false)}
 }}>Send OTP</button><label>Email OTP<input name="key" required pattern="[0-9]{6}" inputMode="numeric" autoComplete="one-time-code"/></label></>}
 {reset&&!otp&&<label>Recovery key<input name="key" type="password" required autoComplete="off"/></label>}
 <label>{reset?'New password':'Password'}<input name="password" required type="password" minLength={8} placeholder="At least 8 characters" autoComplete={login?'current-password':'new-password'}/></label>
 {!login&&<label>Confirm password<input name="confirm" type="password" required autoComplete="new-password"/></label>}
 {err&&<p role="alert">{err}</p>}
 <button className="primary" disabled={busy}>{login?'Sign in':reset?'Reset password':'Register'}</button>
 <div className="row"><button type="button" disabled={busy} onClick={()=>change(login?'register':'login')}>{login?'Create account':'Back to sign in'}</button>
 {login&&<button type="button" disabled={busy} onClick={()=>change('reset')}>Forgot password?</button>}</div>
 </form></div>
}
function Composer({data,act,close}){
 const [kind,task]=useState('Recovery'),[runs,repeat]=useState(1),[saving,save]=useState(false),[err,warn]=useState('')
 async function submit(e){
  e.preventDefault();save(true)
  const f=new FormData(e.currentTarget),d={payload:'',...Object.fromEntries(f),parents:f.getAll('parents').map(Number),notifyMail:f.has('notifyMail')}
  for(let k of ['priority','delay','retries','runs','every'])d[k]=Number(d[k]||0)
  try{await act('/jobs',d);close()}catch(ex){warn(ex.message)}finally{save(false)}
 }
 return <div className="veil"><form className="editor" onSubmit={submit} role="dialog" aria-label="New job">
 <div className="row"><h2>Schedule job</h2><button type="button" onClick={close}>Close</button></div>
 <label>Job name<input autoFocus name="title" required maxLength={100} placeholder="e.g. Process weekly report"/></label>
 <div className="pair"><label>Task<select name="kind" value={kind} onChange={e=>task(e.target.value)}>{tasks.map(k=><option key={k} disabled={k==='Email'&&!data.email}>{k}</option>)}</select></label>
 <label>Priority<select name="priority" defaultValue="2"><option value="3">High</option><option value="2">Normal</option><option value="1">Low</option></select></label></div>
 {tasks.indexOf(kind)>1?<label>{kind==='Email'?'Message to configured inbox':'Input text'}<textarea name="payload" maxLength="4000" required/></label>:<p>{kind==='Recovery'?'Simulates two failures. Allow at least two retries.':'Simulates a permanent outage until attempts run out.'}</p>}
 <div className="pair">{[['retries','Max retries',0,8,3],['delay','Delay (seconds)',0,86400,0],['runs','Total runs',1,30,1],['every','Interval (seconds)',5,604800,60]].map(([key,title,min,max,n])=><label key={key}>{title}<input type="number" name={key} required min={min} max={max} defaultValue={n} disabled={key==='every'&&runs<=1} onChange={key==='runs'?e=>repeat(+e.target.value):undefined}/></label>)}</div>
 {data.jobs.length>0&&<details><summary>Wait for other jobs to finish</summary><p>Choose up to 12. All must complete successfully.</p><div className="parents">{data.jobs.map(j=><label key={j.id}><input type="checkbox" name="parents" value={j.id}/> #{j.id} {j.title} · {j.state}</label>)}</div></details>}
 {data.email?<label><input type="checkbox" name="notifyMail"/> Email the configured inbox on completion or failure</label>:<p>SMTP is off. See README for local email testing.</p>}
 {err&&<p role="alert">{err}</p>}<button className="primary" disabled={saving}>Schedule {runs>1?runs+' runs':'job'}</button></form></div>
}
function Inbox({data,refresh}){
 const [open,toggle]=useState(false),[sent,step]=useState(false),[msg,tell]=useState(''),[busy,lock]=useState(false)
 async function submit(e){
  e.preventDefault()
  const d=Object.fromEntries(new FormData(e.currentTarget))
  lock(true)
  try{
   await send('/inbox',d)
   if(sent){await refresh();toggle(false)}
   else{step(true);tell('Check your inbox. Codes expire in 10 minutes. Wait 60 seconds before requesting another.')}
  }catch{tell('Check your password, email and code. Reopen to request a new code.')}
  finally{lock(false)}
 }
 return <><button onClick={()=>{toggle(!open);step(false);tell('')}}>{open?'Close email settings':'Recovery email'}</button>
 {open&&<article><h2>{data.linked?'Update verified email':'Verify a recovery email'}</h2>
 {data.demo&&<p>Mailpit test only. Anyone with inbox access can read codes. Use disposable accounts.</p>}
 {!data.otp?<p>Email recovery is off. Configure SMTP and restart Studio.</p>:
 <form onSubmit={submit}><label>Email address<input type="email" name="email" required readOnly={sent}/></label>
 <label>Current password<input type="password" name="password" required/></label>
 {sent&&<label>Verification code<input name="code" pattern="[0-9]{6}" required/></label>}
 <p role="status">{msg}</p><button className="primary" disabled={busy}>{sent?'Verify address':'Send verification code'}</button></form>}</article>}
 {!open&&data.linked&&<small className="verified-email">Email verified{data.demo?' · Mailpit test':''}</small>}</>
}
function Dashboard({data,refresh,offline,logout}){
 const [open,show]=useState(false),[query,search]=useState(''),[filter,select]=useState('All'),[err,warn]=useState('')
 const {jobs,workers,busy}=data
 const count=s=>jobs.filter(j=>j.state===s).length
 const done=count('Completed'),dead=count('Dead'),total=done+dead
 const visible=jobs.filter(j=>(filter==='All'||j.state===filter)&&('#'+j.id+' '+j.title+' '+j.kind).toLowerCase().includes(query.toLowerCase()))
 async function act(path,body={}){warn('');await send(path,body);await refresh()}
 function run(path,body){act(path,body).catch(e=>warn(e.message))}
 return <div className="frame"><aside><Brand/><small>JOB STATUS</small>
 {['All',...Object.keys(colors)].map(s=><button key={s} className={filter===s?'selected':''} onClick={()=>select(s)}><em style={{background:colors[s]||'#95ebc9'}}/>{s==='Dead'?'Dead letter':s==='All'?'All jobs':s}<b>{s==='All'?jobs.length:count(s)}</b></button>)}
 <small>LOCAL WORKERS</small><div className="slots">{Array.from({length:workers},(_,i)=><span key={i} title={busy.includes(i+1)?'Busy':'Idle'} className={busy.includes(i+1)?'busy':''}>{i+1}</span>)}</div>
 <p>{workers?busy.length+' busy · '+workers+' slots':'Dispatch paused'}</p>
 {data.admin&&<div className="row"><button disabled={!workers} onClick={()=>run('/workers',workers-1)}>− Remove</button><button disabled={workers>=6} onClick={()=>run('/workers',workers+1)}>+ Add</button></div>}
 <footer><p>{data.user} {data.admin?'· Admin':''}</p><button onClick={logout}>Sign out</button></footer></aside>
 <main><header className="row"><div><small>{offline?'OFFLINE · LAST SNAPSHOT':'● LIVE   /   STUDIO'}</small><h1>Job monitor</h1></div>
 <div className="row"><button onClick={()=>{let next=document.body.dataset.theme==='dark'?'light':'dark';document.body.dataset.theme=next;localStorage.theme=next}}>◐ Theme</button>
 <button className="primary" onClick={()=>show(true)}>＋ New job</button></div></header><Inbox data={data} refresh={refresh}/>
 {err&&<p role="alert">{err}</p>}
 <div className="metrics">{[['Jobs',jobs.length],['Running',count('Running')],['Recovered',jobs.filter(j=>j.state==='Completed'&&j.attempts>1).length],['Success rate',total?Math.round(100*done/total)+'%':'—']].map(([label,value])=><article key={label}><p>{label}</p><strong>{value}</strong></article>)}</div>
 <article><div className="row"><h2>Job distribution</h2><p>Latest 200 · Success rate excludes active and cancelled jobs</p></div>
 <div className="bar">{Object.entries(colors).map(([s,c])=><div key={s} title={s+' '+count(s)} style={{width:100*count(s)/(jobs.length||1)+'%',background:c}}/>)}</div>
 <div className="legend">{Object.keys(colors).map(s=><button key={s} onClick={()=>select(s)}><em style={{background:colors[s]}}/>{s} {count(s)}</button>)}</div></article>
 <article><div className="row"><h2>{filter==='All'?'Recent jobs':filter} · {visible.length}</h2><div className="row"><input type="search" aria-label="Search jobs" placeholder="Search name, task or ID" value={query} onChange={e=>search(e.target.value)}/><a href="/jobs.csv" download>CSV ↓</a><a href="/jobs.pdf" download>PDF ↓</a></div></div>
 {!visible.length&&<div className="empty"><h2>{jobs.length?'No matching jobs':'Your queue is empty'}</h2><p>{jobs.length?'Try another filter or search term.':'Create a Recovery job to watch two retries and a successful run.'}</p><button onClick={()=>{if(jobs.length){search('');select('All')}else show(true)}}>{jobs.length?'Clear filters':'Create first job'}</button></div>}
 {visible.map(j=><details key={j.id}><summary><span className="badge" style={{borderColor:colors[j.state]}}>{j.state}</span><b>#{j.id}　{j.title}</b><p>{j.kind} · {['Low','Normal','High'][j.priority-1]} priority · Attempt {j.attempts}/{j.retries+1} {['Queued','Retrying'].includes(j.state)&&' · Due '+time(j.due)}</p>
 {j.parents.length>0&&<p>Depends on {j.parents.map(id=>'#'+id+' ('+(jobs.find(p=>p.id===id)?.state||'older job')+')').join(', ')}</p>}</summary>
 <p>Created {time(j.created)} · Worker {j.owner||'unassigned'}</p><pre>{j.history||'Waiting for first attempt'}</pre>
 {['Dead','Cancelled','Queued','Retrying'].includes(j.state)&&<button onClick={()=>run('/jobs/'+j.id+(['Dead','Cancelled'].includes(j.state)?'/retry':'/cancel'))}>{['Dead','Cancelled'].includes(j.state)?'Retry now':'Cancel'}</button>}</details>)}</article></main>
 {open&&<Composer data={data} act={act} close={()=>{show(false);search('');select('All')}}/>}</div>
}
function App(){
 const [data,set]=useState(),[offline,fail]=useState(false),[key,keep]=useState('')
 async function refresh(){
  try{const r=await fetch('/jobs');if(r.status===401)set(null);else if(r.ok)set(await r.json());else throw Error();fail(false)}catch{fail(true)}
 }
 useEffect(()=>{refresh();let id=setInterval(()=>{if(!document.hidden)refresh()},2000);return ()=>clearInterval(id)},[])
 if(key)return <div className="access"><Brand/><article><h2>Save your recovery key</h2><p>Keep this key private. You will need it if you forget your password. It is shown only once.</p><pre>{key}</pre><button className="primary" onClick={()=>keep('')}>I saved my key</button></article></div>
 if(data===undefined)return <div className="access">{offline?'Server offline. Retrying…':'Opening RetryFlow…'}</div>
 if(!data)return <Access onDone={k=>{keep(k);refresh()}}/>
 return <Dashboard data={data} refresh={refresh} offline={offline} logout={async()=>{try{await send('/auth/logout',{});set(null)}catch{alert('Sign out failed. Check connection.')}}}/>
}
document.body.dataset.theme=localStorage.theme||'light'
createRoot(document.getElementById('root')).render(<App/>)
