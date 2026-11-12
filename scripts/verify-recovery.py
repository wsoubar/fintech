#!/usr/bin/env python3
"""Ensaio destrutivo apenas de processos em um Compose de TESTE isolado.

Exige FINTECH_RECOVERY_TEST=1 e SMOKE_COMPOSE_PROJECT. Cria dados fictícios,
interrompe app/broker e republica um evento. Preserva volumes e o backup 0600.
Não execute em produção nem em um projeto compartilhado.
"""
import hashlib
import json
import os
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from urllib.parse import urlparse, urlencode

assert os.environ.get('FINTECH_RECOVERY_TEST')=='1', 'Defina FINTECH_RECOVERY_TEST=1 apenas para um ambiente de teste isolado'
project=os.environ['SMOKE_COMPOSE_PROJECT']
assert not os.environ.get('APP_DB_URL'), 'Execute contra o banco padrão fintech de um ambiente isolado'
base=os.environ.get('SMOKE_API_URL','http://localhost:8080')
assert urlparse(base).hostname in ('localhost','127.0.0.1'), 'Somente API local de teste'
compose=['docker','compose','-p',project]
def run(*args,**kwargs):
    return subprocess.run([*compose,*args],check=True,**kwargs)
def sql(query,database='fintech',user='fintech'):
    return run('exec','-T','db','psql','-X','-v','ON_ERROR_STOP=1','-At','-U',user,'-d',database,'-c',query,capture_output=True,text=True).stdout.strip()
def request(method,path,body=None,token=None,key=None):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    if key: headers['Idempotency-Key']=str(key)
    req=urllib.request.Request(base+path,data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
    with urllib.request.urlopen(req,timeout=15) as response:
        data=response.read()
        return json.loads(data) if data else None

def wait(check,seconds=60):
    end=time.monotonic()+seconds
    while True:
        try:
            if check(): return
        except (urllib.error.URLError,ConnectionError,subprocess.CalledProcessError): pass
        assert time.monotonic()<end, 'Timeout aguardando recuperação'
        time.sleep(0.5)

def ready(): return request('GET','/readyz')['status']=='UP'
password='Recovery-test-'+str(uuid.uuid4())
def register(role='CLIENTE'):
    login=str(uuid.uuid4())+'@example.test'
    uid=request('POST','/api/v1/auth/register',{'login':login,'password':password})['id']
    if role!='CLIENTE': sql(f"update app_users set role='{role}' where id='{uid}'")
    token=request('POST','/api/v1/auth/login',{'login':login,'password':password})['accessToken']
    return uid,token

wait(ready)
manager,mt=register('GERENTE')
a,at=register(); b,bt=register()
aa=request('POST','/api/v1/accounts',{},at)['id']
ba=request('POST','/api/v1/accounts',{},bt)['id']
key=request('POST','/api/v1/pix-keys',{},bt)['key']
request('POST','/api/v1/admin/simulated-deposits',{'accountId':aa,'amount':'100','reason':'Recuperação fase 7'},mt,uuid.uuid4())
request_key=uuid.uuid4()
payload={'destinationKey':key,'amount':'4','description':'Recuperação fase 7'}
try:
    run('stop','kafka',stdout=subprocess.DEVNULL)
    receipt=request('POST','/api/v1/transfers',payload,at,request_key)
    assert receipt['status']=='COMPLETED'
    op=receipt['id']
    assert sql(f"select count(*) from event_outbox where operation_id='{op}' and published_at is null")=='1'
    # Simula queda depois do commit e perda da resposta pelo cliente.
    run('kill','-s','SIGKILL','app',stdout=subprocess.DEVNULL)
    run('start','app',stdout=subprocess.DEVNULL)
    wait(ready)
    assert request('POST','/api/v1/transfers',payload,at,request_key)['id']==op
    assert request('GET','/api/v1/accounts/me/balance',token=at)['amount']=='96.00'
    assert request('GET','/api/v1/accounts/me/balance',token=bt)['amount']=='4.00'
    print('PASS: broker indisponível, commit durável, SIGKILL/reinício e replay sem duplicar saldo.',flush=True)
    if os.environ.get('VERIFY_MONITORING')=='1':
        # Backdate explícito de uma fixture, para exercitar o alerta sem esperar dois minutos.
        sql(f"update event_outbox set created_at=clock_timestamp()-interval '2 minutes',next_attempt_at=clock_timestamp()+interval '1 hour' where operation_id='{op}'")
        prometheus='http://localhost:9090'
        def firing():
            query=urlencode({'query':'ALERTS{alertname="FintechOutboxOld",alertstate="firing"}'})
            with urllib.request.urlopen(prometheus+'/api/v1/query?'+query,timeout=10) as response:
                return bool(json.load(response)['data']['result'])
        wait(firing,90)
        import base64
        auth=base64.b64encode(('admin:'+os.environ.get('GRAFANA_ADMIN_PASSWORD','fintech_grafana_local')).encode()).decode()
        dashboard_request=urllib.request.Request('http://localhost:3000/api/dashboards/uid/fintech-operations',headers={'Authorization':'Basic '+auth})
        with urllib.request.urlopen(dashboard_request,timeout=10) as response:
            assert len(json.load(response)['dashboard']['panels'])==12
        print('PASS: alerta FintechOutboxOld em firing no Prometheus e dashboard Grafana com 12 painéis provisionado.',flush=True)
    run('start','kafka',stdout=subprocess.DEVNULL)
    sql("update event_outbox set next_attempt_at=clock_timestamp() where published_at is null")
    wait(lambda: sql(f"select count(*) from consumed_events where operation_id='{op}'")=='1')
    # Janela crítica: broker recebeu, mas o marcador de publicação local se perdeu.
    event=sql(f"select id from event_outbox where operation_id='{op}'")
    sql(f"update event_outbox set published_at=null,next_attempt_at=clock_timestamp() where id='{event}'")
    wait(lambda: sql(f"select published_at is not null from event_outbox where id='{event}'")=='t')
    # Aguarda o grupo alcançar o fim do tópico, incluindo a duplicata republicada.
    def caught_up():
        result=run('exec','-T','kafka','/opt/kafka/bin/kafka-consumer-groups.sh','--bootstrap-server','kafka:19092','--group','fintech-transfer-receipts-v1','--describe',capture_output=True,text=True)
        rows=[line.split() for line in result.stdout.splitlines() if 'fintech.transfers.v1' in line]
        return bool(rows) and all(row[5]=='0' for row in rows)
    wait(caught_up)
    assert sql(f"select count(*) from consumed_events where event_id='{event}'")=='1'
    assert sql(f"select count(*) from ledger_operations where id='{op}'")=='1'
    assert request('GET','/api/v1/accounts/me/balance',token=bt)['amount']=='4.00'
    print('PASS: outbox recuperada e duplicata real pelo Kafka consumida sem repetir efeito.',flush=True)
    run('stop','app',stdout=subprocess.DEVNULL)
    tables=['app_users','customer_accounts','ledger_accounts','ledger_operations','ledger_postings','financial_idempotency',
            'refresh_tokens','pix_keys','limit_requests','fraud_cases','fraud_reviewers','transfer_schedules','event_outbox',
            'consumed_events','event_failures','audit_events','reconciliation_runs','mfa_recovery_codes']
    def fingerprint(database):
        hashes=[sql(f"select md5(coalesce(string_agg(row_to_json(t)::text,'|' order by row_to_json(t)::text),'')) from {table} t",database) for table in tables]
        return hashlib.sha256('|'.join(hashes).encode()).hexdigest()
    original=fingerprint('fintech')
    with tempfile.NamedTemporaryFile(prefix='fintech-phase7-',suffix='.dump',delete=False) as backup:
        backup_path=backup.name
        run('exec','-T','db','pg_dump','-U','fintech','-Fc','fintech',stdout=backup)
    restored='fintech_restore_'+uuid.uuid4().hex[:12]
    run('exec','-T','db','createdb','-U','fintech',restored)
    with open(backup_path,'rb') as backup:
        run('exec','-T','db','pg_restore','--exit-on-error','-U','fintech','-d',restored,stdin=backup)
    assert fingerprint(restored)==original, 'Backup restaurado diverge da origem'
    assert sql('select count(*) from reconciliation_issues',restored)=='0'
    assert sql('select count(*) from reconciliation_issues')=='0'
    assert sql('select current_user',restored,'fintech_app')=='fintech_app'
    for table in ('ledger_operations','ledger_postings','audit_events'):
        assert sql(f"select has_table_privilege(current_user,'{table}','UPDATE') or has_table_privilege(current_user,'{table}','DELETE') or has_table_privilege(current_user,'{table}','TRUNCATE')",restored,'fintech_app')=='f'
    # Restauração mantém resposta idempotente, evento e inbox vinculados à mesma operação.
    assert sql(f"select operation_id from financial_idempotency where actor_id='{a}' and kind='TRANSFER' and request_key='{request_key}'",restored)==op
    assert sql(f"select count(*) from consumed_events c join event_outbox e on e.id=c.event_id where e.operation_id='{op}'",restored)=='1'
    restored_env=dict(os.environ,APP_DB_URL='jdbc:postgresql://db:5432/'+restored)
    run('up','-d','--no-deps','app',env=restored_env,stdout=subprocess.DEVNULL)
    wait(ready)
    assert request('POST','/api/v1/transfers',payload,at,request_key)['id']==op
    assert request('GET','/api/v1/accounts/me/balance',token=at)['amount']=='96.00'
    assert request('GET','/api/v1/accounts/me/balance',token=bt)['amount']=='4.00'
    assert sql('select count(*) from reconciliation_issues',restored)=='0'
    print('PASS: aplicação executada no banco restaurado e replay HTTP preserva operação e saldos.',flush=True)
    print(f'PASS: 18 tabelas idênticas por hash, reconciliação zero e permissões preservadas. Backup: {backup_path}; banco restaurado: {restored}.',flush=True)
finally:
    run('start','kafka',stdout=subprocess.DEVNULL)
    run('up','-d','--no-deps','app',stdout=subprocess.DEVNULL)
    wait(ready)
print('PASS: ensaio de recuperação completo; containers, volumes e backup preservados.',flush=True)
