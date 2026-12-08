# -*- coding: utf-8 -*-
"""Day14 local acceptance. Writes only newly allocated fixture voucher IDs.
Run with the system Python that already has redis/pymysql/requests installed.
Never reruns the legacy broad DELETE seed or resets existing order inventory.
"""
import os
import argparse, concurrent.futures, datetime as dt, hashlib, http.cookiejar
import json, pathlib, random, re, threading, time, sys
import pymysql, redis, requests

ROOT = None
BASE = None
OUT = None
REDIS_DB = 0

class Acceptance:
    def __init__(self):
        cfg=(ROOT/'src/main/resources/application.yaml').read_text('utf8')
        section=cfg.split('datasource:',1)[1].split('redis:',1)[0]
        def val(k):
            value = re.search(r'^\s*'+k+r':\s*(.+)',section,re.M).group(1).strip().strip('\"\'')
            placeholder = re.fullmatch(r'\$\{([A-Z_]+)(?::([^}]*))?\}', value)
            if placeholder:
                name, default = placeholder.groups()
                value = os.environ.get(name, default)
                if value is None:
                    raise ValueError(f"Set environment variable {name} before running acceptance")
            return value
        self.db=pymysql.connect(host='127.0.0.1',user=val('username'),password=val('password'),database='hmdp',autocommit=True,charset='utf8mb4',cursorclass=pymysql.cursors.DictCursor)
        self.r=redis.Redis(host='127.0.0.1',db=REDIS_DB,decode_responses=True,socket_timeout=5)
        self.evidence_path=OUT/('acceptance-'+dt.datetime.now().strftime('%Y%m%d-%H%M%S')+'.json')
        self.record={'base_url':BASE,'project_root':str(ROOT),'redis_db':REDIS_DB,'started_at':dt.datetime.now().isoformat(),'checks':[],'fixtures':{},'limitations':['Only three existing test users; functional contention verification, no throughput claims.','Scene enabled=0 controls recommendation visibility; it is not assumed to ban direct purchases.']}
        self.cookies={}
        self.ids={}
    def sql(self,q,args=None):
        with self.db.cursor() as c:
            c.execute(q,args)
            return c.fetchall() if c.description else c.rowcount
    def check(self,name,passed,**evidence):
        item={'name':name,'pass':bool(passed),**evidence}
        self.record['checks'].append(item)
        print(name,'PASS' if passed else 'FAIL',flush=True)
        self.save()
    def save(self):
        payload=json.dumps(self.record,ensure_ascii=False,indent=2,default=str)
        self.evidence_path.write_text(payload,encoding='utf8')
        (OUT/'acceptance.json').write_text(payload,encoding='utf8')
    def http(self,method,path,uid=None,**kw):
        res=requests.request(method,BASE+path,cookies=self.cookies.get(uid,{}),timeout=12,**kw)
        try:body=res.json()
        except ValueError:body={'raw':res.text[:300]}
        return {'http':res.status_code,'body':body}
    def login(self):
        users=self.sql('SELECT id,phone,password FROM tb_user WHERE id IN (1,2,4) ORDER BY id')
        assert len(users)==3,'Expected three existing test users'
        for u in users:
            s=requests.Session()
            res=s.post(BASE+'/user/login',json={'phone':u['phone'],'password':u['password']},timeout=8)
            assert res.status_code==200 and res.json().get('success'),f"Login failed for test user {u['id']}"
            self.cookies[u['id']]=s.cookies.get_dict()
        self.record['login_users']=[1,2,4]
    def groups(self): return self.r.xinfo_groups('stream.orders')
    def queue_drained(self):
        groups=self.groups()
        g=next(x for x in groups if x['name']=='g1')
        unread=self.r.xread({'stream.orders':g['last-delivered-id']},count=1)
        return g['pending']==0 and not unread
    def fixture(self,label,offset,stock=3,status=1,enabled=1,window='active',price=2000):
        vid=self.base+offset
        assert not self.sql('SELECT id FROM tb_voucher WHERE id=%s',(vid,)),'Fixture ID occupied'
        now=self.sql('SELECT NOW() AS now')[0]['now']
        start,end=now-dt.timedelta(hours=2),now+dt.timedelta(days=2)
        if window=='future':start,end=now+dt.timedelta(days=1),now+dt.timedelta(days=2)
        if window=='expired':start,end=now-dt.timedelta(days=2),now-dt.timedelta(days=1)
        self.sql('INSERT INTO tb_voucher(id,shop_id,title,sub_title,rules,pay_value,actual_value,type,status) VALUES(%s,1,%s,%s,%s,%s,%s,1,%s)',(vid,'Day14 acceptance '+label,'isolated fixture','local test only',price,price+500,status))
        self.sql('INSERT INTO tb_seckill_voucher(voucher_id,stock,begin_time,end_time) VALUES(%s,%s,%s,%s)',(vid,stock,start,end))
        self.sql('INSERT INTO tb_voucher_scene(voucher_id,scene_code,priority,enabled) VALUES(%s,%s,1,%s)',(vid,'jucan',enabled))
        self.r.set(f'seckill:stock:{vid}',stock)
        self.ids[label]=vid
        self.record['fixtures'][label]={'voucher_id':vid,'initial_stock':stock,'status':status,'enabled':enabled,'begin_time':start,'end_time':end,'price_fen':price}
        self.save()
        return vid
    def state(self,vid):
        rows=self.sql('SELECT id,user_id,voucher_id,status FROM tb_voucher_order WHERE voucher_id=%s ORDER BY id',(vid,))
        dbstock=self.sql('SELECT stock FROM tb_seckill_voucher WHERE voucher_id=%s',(vid,))[0]['stock']
        return {'orders':rows,'db_stock':dbstock,'redis_stock':int(self.r.get(f'seckill:stock:{vid}')),'buyers':sorted(self.r.smembers(f'seckill:order:{vid}')),'groups':self.groups()}
    def converge(self,vid,accepted,seconds=15):
        deadline=time.monotonic()+seconds
        stable=0
        while time.monotonic()<deadline:
            state=self.state(vid)
            stored={str(x['id']) for x in state['orders']}
            if all(str(x) in stored for x in accepted) and self.queue_drained():
                stable+=1
                if stable>=3:return True,state
            else:stable=0
            time.sleep(.15)
        return False,self.state(vid)
    def order(self,vid,uid):return self.http('POST',f'/voucher-order/seckill/{vid}',uid)
    def blocked(self,label,expected):
        vid=self.ids[label];before=self.state(vid);stream_before=self.r.xinfo_stream('stream.orders')['last-generated-id']
        res=self.order(vid,1)
        accepted=[res['body']['data']] if res['body'].get('success') and 'data' in res['body'] else []
        done,after=self.converge(vid,accepted)
        passed=res['body'].get('success') is False and (res['body'].get('errorMsg')==expected if expected is not None else res['body'].get('errorMsg') not in (None,'服务器异常')) and after['orders']==before['orders'] and after['db_stock']==before['db_stock'] and after['redis_stock']==before['redis_stock'] and self.r.xinfo_stream('stream.orders')['last-generated-id']==stream_before
        self.check(label+'_reject',passed,response=res,before=before,after=after,converged=done)
        return passed
    def concurrent(self,label,users,expected):
        vid=self.ids[label];initial=self.record['fixtures'][label]['initial_stock'];barrier=threading.Barrier(len(users))
        def worker(uid):
            barrier.wait(timeout=10);start=time.perf_counter_ns()
            response=self.order(vid,uid)
            return {'user_id':uid,'start_ns':start,'end_ns':time.perf_counter_ns(),'response':response}
        with concurrent.futures.ThreadPoolExecutor(max_workers=len(users)) as pool:
            futures=[pool.submit(worker,u) for u in users];results=[f.result() for f in futures]
        accepted=[x['response']['body']['data'] for x in results if x['response']['body'].get('success')]
        done,state=self.converge(vid,accepted)
        per_user={}
        for row in state['orders']:per_user[row['user_id']]=per_user.get(row['user_id'],0)+1
        intervals_overlap=max(x['start_ns'] for x in results)<min(x['end_ns'] for x in results)
        passed=done and intervals_overlap and len(accepted)==expected and len(state['orders'])==expected and max(per_user.values(),default=0)<=1 and state['db_stock']==state['redis_stock']==initial-expected and len(state['buyers'])==expected
        self.check(label,passed,request_count=len(users),accepted_count=len(accepted),converged=done,all_requests_overlap=intervals_overlap,initial_stock=initial,state=state,responses=results)
    def run(self):
        source=(ROOT/'src/main/resources/seckill.lua').read_text('utf8')
        assert "tonumber(redis.call('time')[1])" in source,'First fix seckill.lua line 20 and rebuild/restart application'
        self.record['source_sha256']=hashlib.sha256(source.encode()).hexdigest()
        assert self.queue_drained(),'Existing Stream pending/unread messages; resolve before fixture writes'
        self.login()
        self.base=914000000+random.SystemRandom().randrange(1,40000)*20
        cases=[('valid',3,1,1,'active'),('future',2,1,1,'future'),('expired',2,1,1,'expired'),('unlisted',2,2,1,'active'),('disabled_scene',2,1,0,'active'),('zero_stock',0,1,1,'active'),('same_user_concurrent',3,1,1,'active'),('multi_user_concurrent',2,1,1,'active'),('ends_during_test',3,1,1,'active')]
        for i,(label,stock,status,enabled,window) in enumerate(cases):self.fixture(label,i,stock,status,enabled,window)
        # Expire exactly one recommendation key; do not stop Redis or touch stock/order keys.
        key='recommend:scene:jucan:v1';self.r.pexpire(key,1);time.sleep(.03)
        response=self.http('GET','/voucher/recommend?scene=jucan&budget=20&pageSize=100')
        items=response['body'].get('data',[]);ids=[x['voucherId'] for x in items]
        forbidden=[self.ids[k] for k in ['future','expired','unlisted','disabled_scene','zero_stock']]
        self.check('recommend_filters_and_exact_budget',response['body'].get('success') and self.ids['valid'] in ids and not any(x in ids for x in forbidden) and all(x['payValue']<=2000 for x in items),response=response,fixture_ids=self.ids)
        self.check('cache_rebuild_after_expiry',self.r.exists(key) and 0<self.r.pttl(key)<=75000,ttl_ms=self.r.pttl(key))
        empty=self.http('GET','/voucher/recommend?scene=jucan&budget=1')
        self.check('low_budget_empty',empty['body'].get('success') and empty['body'].get('data')==[] and empty['body'].get('total')==0,response=empty)
        anon=self.order(self.ids['valid'],None)
        self.check('anonymous_401',anon['http']==401,response=anon)
        guard_future=self.blocked('future','秒杀未开始')
        guard_expired=self.blocked('expired','秒杀已结束')
        self.blocked('zero_stock','库存不足')
        # A failed runtime time-guard means the live application is not ready for concurrency acceptance.
        if not (guard_future and guard_expired):
            self.record['stopped_reason']='Runtime time-window guards failed. Check live loaded Lua/Java; concurrency not executed.'
            return
        valid=self.order(self.ids['valid'],1);oid=valid['body'].get('data')
        done,state=self.converge(self.ids['valid'],[oid] if oid else [])
        self.check('recommend_to_order_persistence',valid['body'].get('success') and done and len(state['orders'])==1,response=valid,state=state,converged=done)
        if oid and state['orders']:
            own=self.http('GET',f'/voucher-order/result/{oid}',1);other=self.http('GET',f'/voucher-order/result/{oid}',2)
            self.check('owner_created',own['body'].get('data',{}).get('status')=='CREATED',response=own)
            self.check('other_user_rejected',other['body'].get('success') is False and other['body'].get('errorMsg')=='无权查看他人订单',response=other)
            before=self.state(self.ids['valid'])
            mid=self.r.xadd('stream.orders',{'userId':'1','voucherId':str(self.ids['valid']),'id':str(oid)})
            done,after=self.converge(self.ids['valid'],[oid])
            self.check('duplicate_stream_message',done and before['orders']==after['orders'] and before['db_stock']==after['db_stock'] and before['redis_stock']==after['redis_stock'],message_id=mid,before=before,after=after,converged=done)
        # status=2 is the existing project's documented off-shelf value. Scene enabled is a separate concept.
        self.blocked('unlisted','优惠券未上架，暂不可抢购')
        self.concurrent('same_user_concurrent',[1]*12,1)
        self.concurrent('multi_user_concurrent',[1,2,4]*4,2)
        vid=self.ids['ends_during_test']
        self.sql('UPDATE tb_seckill_voucher SET end_time=DATE_ADD(NOW(),INTERVAL 5 SECOND) WHERE voucher_id=%s',(vid,))
        first=self.order(vid,1);oid=first['body'].get('data');done,before=self.converge(vid,[oid] if oid else [])
        time.sleep(6)
        after_response=self.order(vid,2);done,after=self.converge(vid,[oid] if oid else [])
        self.check('activity_ends_between_requests',first['body'].get('success') and after_response['body'].get('success') is False and after_response['body'].get('errorMsg')=='秒杀已结束' and len(after['orders'])==1 and after['db_stock']==after['redis_stock']==2,first_response=first,after_end_response=after_response,state=after)
        self.record['final_groups']=self.groups();self.record['queue_drained']=self.queue_drained()
        self.record['cleanup_note']='Fixtures retained for evidence. No existing coupons/orders were deleted or reset.'
    def pending_probe(self, wait_seconds=45):
        """验证待测应用能自动接管闲置消息；不停止应用，不重新 XADD。"""
        assert self.queue_drained(), 'Existing Stream backlog; resolve before this probe'
        response=self.http('GET','/voucher/recommend?scene=jucan&budget=1')
        assert response['body'].get('success'), 'Application is not ready'
        self.record['mode']='pending_probe'
        self.base=917000000+random.SystemRandom().randrange(1,40000)*10
        stale=self.fixture('pending_probe_stale',0,stock=2)
        busy=self.fixture('pending_probe_lock',1,stock=2)
        other=self.fixture('pending_probe_progress',2,stock=1)
        lua=(ROOT/'src/main/resources/seckill.lua').read_text('utf8')
        base_order=7000000000000000+random.SystemRandom().randrange(1,1000000000)
        def queue(vid,uid,oid,client=None):
            now=int(self.r.time()[0])
            return (client or self.r).eval(lua,2,f'seckill:stock:{vid}',f'seckill:order:{vid}',vid,uid,oid,now-3600,now+3600)
        fake='probe-stopped-'+str(base_order)
        self.record['fake_consumers']=[fake]
        # MULTI 内先入队再由模拟的停止消费者读取，避免与真实消费者抢首条消息。
        pipe=self.r.pipeline(transaction=True)
        queue(stale,1,base_order,pipe)
        pipe.xreadgroup('g1',fake,{'stream.orders':'>'},count=1)
        replies=pipe.execute()
        assert replies[0]==0 and replies[1], 'Could not reserve pending test message'
        message_id=replies[1][0][1][0][0]
        initial=self.r.xpending_range('stream.orders','g1',message_id,message_id,1)
        assert initial and initial[0]['consumer']==fake, 'Pending setup raced with another consumer'
        done,state=self.converge(stale,[base_order],seconds=wait_seconds)
        self.check('idle_pending_auto_claim',done and len(state['orders'])==1 and state['db_stock']==state['redis_stock']==1,
                   original_message_id=message_id,initial_pending=initial,state=state,new_xadd_after_setup=0,
                   http_seckill_requests=0,wait_seconds=wait_seconds)
        assert done, 'Idle pending was not recovered; keep fixtures for investigation'
        lock_key='lock:order:4';holder='pending-probe-'+str(base_order)
        assert not self.r.exists(lock_key), 'User 4 lock is busy; do not overwrite it'
        # SETNX 风格的 Lua 原子建立测试锁，避免检查和写入之间覆盖真实锁。
        acquired=self.r.eval("if redis.call('exists',KEYS[1])==0 then redis.call('hset',KEYS[1],ARGV[1],1);redis.call('pexpire',KEYS[1],15000);return 1 end;return 0",1,lock_key,holder)
        assert acquired==1, 'Could not acquire isolated test lock'
        try:
            assert queue(busy,4,base_order+1)==0
            assert queue(other,2,base_order+2)==0
            deadline=time.monotonic()+5
            while time.monotonic()<deadline:
                busy_state=self.state(busy);other_state=self.state(other)
                pending=self.r.xpending_range('stream.orders','g1','-','+',100)
                matching=[]
                for item in pending:
                    entries=self.r.xrange('stream.orders',item['message_id'],item['message_id'])
                    if entries and entries[0][1].get('id')==str(base_order+1):matching.append(item)
                if matching and other_state['orders']:break
                time.sleep(.1)
            self.check('busy_lock_not_acked_and_other_message_progresses',
                       not busy_state['orders'] and len(other_state['orders'])==1 and bool(matching),
                       busy_state=busy_state,other_state=other_state,pending=matching)
        finally:
            # 只释放本脚本拥有的测试锁；15秒 TTL 是异常中断的兜底。
            self.r.eval("if redis.call('hexists',KEYS[1],ARGV[1])==1 then return redis.call('del',KEYS[1]) end;return 0",1,lock_key,holder)
        done,state=self.converge(busy,[base_order+1])
        self.check('pending_recovers_after_lock_release',done and len(state['orders'])==1 and state['db_stock']==state['redis_stock']==1,state=state)
        self.record['final_groups']=self.groups();self.record['queue_drained']=self.queue_drained()

    def cleanup_fixtures(self):
        """仅清理本次新建的精确 ID；失败时不调用，保留调查证据。"""
        assert self.queue_drained(), 'Do not clean fixtures while messages are unfinished'
        ids=[x['voucher_id'] for x in self.record['fixtures'].values()]
        if not ids:return
        marks=','.join(['%s']*len(ids))
        rows=self.sql('SELECT id,title FROM tb_voucher WHERE id IN ('+marks+')',ids)
        assert len(rows)==len(ids) and all(x['title'].startswith('Day14 acceptance ') for x in rows)
        orders=self.sql('SELECT id,user_id,voucher_id,status FROM tb_voucher_order WHERE voucher_id IN ('+marks+')',ids)
        assert all(x['user_id'] in [1,2,4] for x in orders), 'Unexpected user order; preserve fixtures'
        self.record['cleanup']={'voucher_ids':ids,'orders_before_cleanup':orders}
        self.db.begin()
        try:
            self.sql('DELETE FROM tb_voucher_order WHERE voucher_id IN ('+marks+')',ids)
            self.sql('DELETE FROM tb_voucher_scene WHERE voucher_id IN ('+marks+')',ids)
            self.sql('DELETE FROM tb_seckill_voucher WHERE voucher_id IN ('+marks+')',ids)
            self.sql('DELETE FROM tb_voucher WHERE id IN ('+marks+')',ids)
            self.db.commit()
        except Exception:
            self.db.rollback();raise
        keys=[key for vid in ids for key in (f'seckill:stock:{vid}',f'seckill:order:{vid}')]
        keys += [f"seckill:result:{o['id']}" for o in orders]
        self.r.delete(*keys)
        self.r.delete('recommend:scene:jucan:v1')
        for fake in self.record.get('fake_consumers',[]):
            assert not self.r.xpending_range('stream.orders','g1','-','+',1,consumername=fake)
            self.r.xgroup_delconsumer('stream.orders','g1',fake)
        self.record['cleanup']['remaining_vouchers']=self.sql('SELECT COUNT(*) AS n FROM tb_voucher WHERE id IN ('+marks+')',ids)[0]['n']
        self.record['cleanup_note']="Only this run's exact fixture IDs were removed. Existing orders/stocks were not reset."
        self.save()

    def finish(self):
        self.record['finished_at']=dt.datetime.now().isoformat();self.save();self.db.close()

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run',action='store_true',help='Create isolated fixtures and run local acceptance')
    parser.add_argument('--pending-probe',action='store_true',help='Probe stale pending takeover and lock contention; creates local fixtures')
    parser.add_argument('--pending-wait-seconds',type=int,default=45)
    parser.add_argument('--cleanup-fixtures',action='store_true',help="After success remove only this run's fixture IDs")
    parser.add_argument('--project-root',type=pathlib.Path,default=pathlib.Path(__file__).resolve().parent)
    parser.add_argument('--base-url',default='http://127.0.0.1:8081')
    parser.add_argument('--redis-db',type=int,default=0,help='Must match the application StringRedisTemplate database')
    parser.add_argument('--evidence-dir',type=pathlib.Path)
    args=parser.parse_args()
    ROOT=args.project_root.resolve();BASE=args.base_url.rstrip('/');REDIS_DB=args.redis_db;OUT=args.evidence_dir or ROOT/'target/day14-acceptance';OUT.mkdir(parents=True,exist_ok=True)
    if not (args.run or args.pending_probe):parser.print_help();sys.exit(0)
    if args.run and args.pending_probe:parser.error("Choose --run or --pending-probe, not both")
    a=Acceptance()
    try:
        if args.pending_probe:a.pending_probe(args.pending_wait_seconds)
        else:a.run()
        if args.cleanup_fixtures and a.record['checks'] and all(c['pass'] for c in a.record['checks']) and not a.record.get('stopped_reason'):a.cleanup_fixtures()
    except Exception as e:
        a.record['execution_error']=type(e).__name__+': '+str(e)
        print('Execution stopped:',type(e).__name__,str(e),flush=True)
    finally:a.finish()
    checks=a.record['checks'];print('Evidence:',OUT/'acceptance.json',flush=True)
    sys.exit(0 if checks and all(x['pass'] for x in checks) and not a.record.get('stopped_reason') and not a.record.get('execution_error') else 1)
