import base64, json, os, re, sys, hashlib
import urllib.request as http
import urllib.error as error
import urllib.parse as url

# This file is delivered over SSH stdin. No user-provided URL or script is evaluated.
p = json.loads(base64.b64decode(PAYLOAD))
port=p.get('port',8080)
context=p.get('contextPath','')
if not isinstance(port,int) or not 1<=port<=65535 or not re.fullmatch(r'(?:/[A-Za-z0-9_-]{1,40}){0,4}',context):
    print('ERROR:JENKINS_INVALID_ENDPOINT');sys.exit(1)
BASE = 'http://127.0.0.1:'+str(port)+context
class NoRedirect(http.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None
client = http.build_opener(http.ProxyHandler({}), NoRedirect())
auth = 'Basic ' + base64.b64encode((p['username'] + ':' + p['apiToken']).encode()).decode()

def request(path, post=False):
    req = http.Request(BASE + path, data=b'' if post else None,
                       headers={'Authorization':auth, 'Accept':'application/json'}, method='POST' if post else 'GET')
    try:
        with client.open(req, timeout=10) as r:
            body = r.read(1048577)
            if len(body) > 1048576:
                raise ValueError('RESPONSE_TOO_LARGE')
            return (json.loads(body) if body.strip() else {}, r.headers)
    except error.HTTPError as e:
        raise ValueError({401:'AUTH',403:'FORBIDDEN',404:'NOT_FOUND',400:'REJECTED'}.get(e.code,'UPSTREAM'))

def jobpath(name):
    if not re.fullmatch(r'[A-Za-z0-9_. -]{1,80}(?:/[A-Za-z0-9_. -]{1,80}){0,7}',name) or any(x in ('.','..') for x in name.split('/')):
        raise ValueError('INVALID_JOB')
    return ''.join('/job/' + url.quote(x,safe='') for x in name.split('/'))

def summary(b):
    return {k:b.get(k) for k in ('number','building','result','duration','timestamp')}

def run():
    op=p['operation']
    if READ_ONLY and op not in ('jobs','queue','build'):
        raise ValueError('INVALID_OPERATION')
    if op=='jobs':
        tree='jobs[name,fullName,_class,color,buildable,lastBuild[number,building,result,timestamp],property[parameterDefinitions[name]]]'
        pending=['']; visited=0
        jobs=[]
        while pending and visited<20 and len(jobs)<200:
            folder=pending.pop(0);visited+=1
            data,_=request((jobpath(folder) if folder else '')+'/api/json?tree='+url.quote(tree,safe=''))
            # Each folder query uses the same authenticated account; URLs returned by Jenkins are never fetched.
            for j in data.get('jobs',[]):
                name=j.get('fullName') or ((folder+'/') if folder else '')+j.get('name','')
                cls=j.get('_class','')
                if 'Folder' in cls or 'MultiBranch' in cls or 'OrganizationFolder' in cls:
                    if name.count('/')<7: pending.append(name)
                    continue
                params=any(x.get('parameterDefinitions') for x in j.get('property',[]))
                jobs.append({'name':name,'color':j.get('color'),'buildable':j.get('buildable') is True and not params,
                             'parameterized':params,'lastBuild':summary(j['lastBuild']) if j.get('lastBuild') else None})
                if len(jobs)>=200:break
        return {'connected':True,'endpoint':'127.0.0.1:'+str(port)+context,'jobs':jobs,'truncated':bool(pending) or len(jobs)>=200}
    job=p.get('job','')
    if op=='build':
        data,_=request(jobpath(job)+'/'+str(p['buildNumber'])+'/api/json')
        return dict(summary(data),state='BUILDING' if data.get('building') else 'FINISHED')
    if op=='queue':
        data,_=request('/queue/item/'+str(p['queueId'])+'/api/json')
        exe=data.get('executable') or {}
        # Jenkins queue URLs are never fetched. The task binding is compared instead.
        task=data.get('task') or {}
        full_name=task.get('fullName')
        task_path=url.unquote(url.urlsplit(task.get('url','')).path).rstrip('/')
        expected_path=url.unquote(jobpath(job))
        if full_name:
            same_job=full_name==job
        elif task_path:
            same_job=task_path in (expected_path,context+expected_path)
        else:
            same_job='/' not in job and task.get('name')==job
        if not same_job:
            raise ValueError('QUEUE_MISMATCH')
        return {'state':'CANCELLED' if data.get('cancelled') else 'BUILDING' if exe.get('number') else 'QUEUED',
                'queueId':p['queueId'],'buildNumber':exe.get('number'),'message':'等待执行器或调度条件' if not exe.get('number') else '已分配构建号'}
    if op!='trigger':
        raise ValueError('INVALID_OPERATION')
    data,_=request(jobpath(job)+'/api/json?tree=buildable,property[parameterDefinitions[name]]')
    if data.get('buildable') is not True or any(x.get('parameterDefinitions') for x in data.get('property',[])):
        raise ValueError('NOT_BUILDABLE')
    # A durable receipt is created BEFORE the single POST; even a lost SSH response is never replayed.
    folder='/var/lib/opsmind-jenkins/requests'
    os.makedirs(folder,mode=0o700,exist_ok=True)
    key=hashlib.sha256((p['operator']+':'+p['requestId']).encode()).hexdigest()
    target=folder+'/'+key+'.json'
    binding=hashlib.sha256((BASE+':'+job).encode()).hexdigest()
    try:
        fd=os.open(target,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
    except FileExistsError:
        with open(target) as f: old=json.load(f)
        if old.get('binding')!=binding:
            raise ValueError('REQUEST_CONFLICT')
        return old
    receipt={'binding':binding,'state':'UNKNOWN','message':'请求已登记，结果待核对；不会自动重复触发'}
    with os.fdopen(fd,'w') as f:
        json.dump(receipt,f);f.flush();os.fsync(f.fileno())
    _,headers=request(jobpath(job)+'/build',True)
    location=url.urlparse(headers.get('Location',''))
    match=re.fullmatch(re.escape(context)+r'/queue/item/([0-9]+)/?',location.path)
    if not match:
        return receipt
    receipt={'binding':binding,'state':'QUEUED','queueId':int(match.group(1)),'message':'Jenkins已接收，等待分配真实构建号'}
    temp=target+'.tmp'
    with open(temp,'w') as f:
        json.dump(receipt,f);f.flush();os.fsync(f.fileno())
    os.replace(temp,target)
    return receipt

try:
    print(json.dumps(run(),ensure_ascii=False))
except ValueError as e:
    allowed={'AUTH','FORBIDDEN','NOT_FOUND','REJECTED','UPSTREAM','RESPONSE_TOO_LARGE','INVALID_JOB','QUEUE_MISMATCH','NOT_BUILDABLE','REQUEST_CONFLICT','INVALID_OPERATION'}
    print('ERROR:JENKINS_'+(str(e) if str(e) in allowed else 'INVALID_RESPONSE'))
    sys.exit(1)
except Exception:
    print('ERROR:JENKINS_CONNECTION')
    sys.exit(1)
