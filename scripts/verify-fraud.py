#!/usr/bin/env python3
"""Jornada com dados fictícios em um Compose local exclusivo para testes.

Requer o projeto Compose iniciado, as duas chaves APP_* exportadas e Python 3.
Cria usuários/contas e provisiona um gerente de teste no banco desse projeto.
Não execute contra um ambiente compartilhado ou de produção.
"""
import urllib.request, json, uuid, subprocess, os, time
from decimal import Decimal
base=os.environ.get('SMOKE_API_URL','http://localhost:8080')
project=os.environ.get('SMOKE_COMPOSE_PROJECT','fintech-phase6')
def request(method,path,body=None,token=None,key=None):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    if key: headers['Idempotency-Key']=str(key)
    data=None if body is None else json.dumps(body).encode()
    req=urllib.request.Request(base+path,data=data,headers=headers,method=method)
    with urllib.request.urlopen(req,timeout=10) as r:
        content=r.read(); return json.loads(content) if content else None
for attempt in range(30):
    try:
        assert request('GET','/readyz')['status']=='UP';break
    except Exception:
        if attempt==29:raise
        time.sleep(1)
password='Phase6-test-'+str(uuid.uuid4())
def register():
    login=str(uuid.uuid4())+'@example.test'
    user=request('POST','/api/v1/auth/register',{'login':login,'password':password})['id']
    return login,user
manager_login,manager=register()
subprocess.run(['docker','compose','-p',project,'exec','-T','db','psql','-U','fintech','-d','fintech','-v','ON_ERROR_STOP=1','-c',f"update app_users set role='GERENTE' where id='{manager}'; insert into fraud_reviewers(user_id) values ('{manager}');"],check=True,stdout=subprocess.DEVNULL)
def login(name):return request('POST','/api/v1/auth/login',{'login':name,'password':password})['accessToken']
mt=login(manager_login)
a_login,a=register();b_login,b=register();at=login(a_login);bt=login(b_login)
aa=request('POST','/api/v1/accounts',{},at)['id'];ba=request('POST','/api/v1/accounts',{},bt)['id']
bkey=request('POST','/api/v1/pix-keys',{},bt)['key']
request('POST','/api/v1/admin/simulated-deposits',{'accountId':aa,'amount':'100','reason':'Smoke fase 6'},mt,uuid.uuid4())
for i in range(6):
    key=uuid.uuid4();payload={'destinationKey':bkey,'amount':'1','description':'Smoke fase 6'}
    result=request('POST','/api/v1/transfers',payload,at,key)
    assert result['status']==('COMPLETED' if i<5 else 'AWAITING_REVIEW'), result
case=result['id']
bal=request('GET','/api/v1/accounts/me/balance',token=at)
assert bal['amount']=='95.00' and bal['reserved']=='1.00' and bal['available']=='94.00',bal
assert request('POST','/api/v1/transfers',payload,at,key)['id']==case
approved=request('POST',f'/api/v1/admin/fraud-cases/{case}/decision',{'approve':True,'reason':'Origem confirmada no smoke'},mt)
assert approved['status']=='COMPLETED'
assert request('POST',f'/api/v1/admin/fraud-cases/{case}/decision',{'approve':True,'reason':'Retry após perda de resposta'},mt)['id']==approved['id']
assert request('POST','/api/v1/transfers',payload,at,key)['id']==approved['id']
bal=request('GET','/api/v1/accounts/me/balance',token=at)
assert bal['amount']=='94.00' and bal['reserved']=='0.00' and bal['available']=='94.00',bal
assert request('GET','/api/v1/accounts/me/balance',token=bt)['amount']=='6.00'
assert len(request('GET','/api/v1/accounts/me/statement',token=bt))==6
assert request('GET',f"/api/v1/transfers/{approved['id']}",token=at)['status']=='COMPLETED'
for attempt in range(30):
    result=subprocess.run(['docker','compose','-p',project,'exec','-T','db','psql','-U','fintech','-d','fintech','-At','-c',f"select count(*) from consumed_events c join ledger_operations o on o.id=c.operation_id where o.account_id='{aa}';"],check=True,capture_output=True,text=True)
    if result.stdout.strip()=='6':break
    if attempt==29:raise AssertionError('Consumo Kafka incompleto: '+result.stdout)
    time.sleep(1)
print('PASS: cadastro/login, abertura de contas, depósito HTTP, 5 transferências, caso com reserva, retry, aprovação idempotente, saldos/extrato/comprovante e 6 eventos Kafka consumidos.')
