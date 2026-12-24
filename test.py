"""Run against an idle, disposable Studio database."""
import urllib.request as u,urllib.error,http.cookiejar,json,time,hashlib,secrets,os
base='http://127.0.0.1:'+os.getenv('PORT','8080')
def client():return u.build_opener(u.HTTPCookieProcessor(http.cookiejar.CookieJar()))
browser=client()
def request(path,data=None,who=None,code=200):
    req=u.Request(base+path,None if data is None else json.dumps(data).encode(),{'Content-Type':'application/json'})
    try:r=(who or browser).open(req)
    except urllib.error.HTTPError as e:r=e
    b=r.read()
    assert r.code==code,(path,r.code,b[:150])
    if code==200:return json.loads(b) if 'application/json' in r.headers['Content-Type'] else b
creds=dict(name='qa_'+secrets.token_hex(5),password=secrets.token_hex(12))
request('/jobs',code=401)
key=request('/auth/register',creds)['key']
def data():return request('/jobs')
def rows():return {j['id']:j for j in data()['jobs']}
def add(k,**opts):
    d=dict(title=k,kind=k,payload='hello java',priority=2,retries=2 if k=='Recovery' else 0,delay=0)
    request('/jobs',dict(d,**opts))
    return max(rows())
admin=data()['admin']
if admin:request('/workers',0)
a,b,c,d=[add(k) for k in ['Recovery','Failure','SHA-256','Words']]
e=add('Words',delay=60)
request(f'/jobs/{e}/cancel',{})
child=add('Words',parents=[a,d])
blocked=add('Words',parents=[b])
repeat=add('Words',every=5,runs=2)
if admin:
    assert rows()[a]['attempts']==0
    request('/workers',3)
user2=client()
request('/auth/register',dict(creds,name=creds['name']+'x'),user2)
assert request('/jobs',who=user2)['jobs']==[]
request('/workers',1,user2,400)
request(f'/jobs/{a}/cancel',{},user2,400)
assert rows()[child]['attempts']==0
for _ in range(50):
    r=rows()
    if r[child]['state']=='Completed':break
    time.sleep(.5)
assert r[a]['attempts']==3 and r[a]['state']=='Completed'
assert r[b]['state']=='Dead' and r[e]['state']=='Cancelled'
assert r[c]['result']==hashlib.sha256(b'hello java').hexdigest()
assert r[d]['result']=='Word count = 2'
assert r[child]['state']=='Completed' and r[blocked]['attempts']==0
assert r[repeat]['state']==r[repeat-1]['state']=='Completed'
request(f'/jobs/{b}/retry',{})
assert 'Manual retry' in rows()[b]['history']
assert request('/jobs.csv').startswith(b'ID,')
assert request('/jobs.pdf').startswith(b'%PDF')
other=client()
reset=dict(creds,password=secrets.token_hex(12),key=key)
request('/auth/reset',reset,other)
request('/jobs',code=401)
request('/auth/reset',reset,code=400)
request('/auth/login',creds,code=400)
request('/auth/login',reset)
assert child in rows()
if admin:request('/workers',2)
print('PASS: auth, isolation, reset, jobs, retries, dependencies, repeat, exports')
