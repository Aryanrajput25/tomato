import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {writeFileSync} from 'node:fs';
const base=process.env.API_URL;
assert.ok(base, 'API_URL required');
const observations=[];
async function call(name,path,body,token,expected=200) {
  const at=performance.now();
  const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json',...(token?{Authorization:`Bearer ${token}`}:{})},...(body===undefined?{}:{body:JSON.stringify(body)}),signal:AbortSignal.timeout(20000)});
  observations.push({name,status:r.status,elapsed_ms:Math.round(performance.now()-at)});
  assert.equal(r.status,expected,name);
  const text=await r.text();return (r.headers.get('content-type')||'').includes('json')?JSON.parse(text):text;
}
const html=await call('public_landing','/');
assert.ok(html.includes('href="/docs"')&&html.includes('href="/actuator/health"'));
const email=`public-check-${randomUUID()}@example.invalid`,password=`Secure-${randomUUID()}`;
const user=await call('registration','/api/auth/register',{email,password},null,201);
assert.equal(user.role,'CUSTOMER');
const session=await call('login','/api/auth/login',{email,password});
assert.equal(session.id,user.id);
await call('wrong_password','/api/auth/login',{email,password:password+'x'},null,401);
await call('protected_anonymous','/api/ops/delays',undefined,null,401);
await call('customer_role_denied','/api/ops/delays',undefined,session.token,403);
const forged=session.token.slice(0,session.token.lastIndexOf('.')+1)+'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
await call('forged_jwt_denied','/api/ops/delays',undefined,forged,401);
writeFileSync('reports/render-cycle-auth.json',JSON.stringify({timestamp:new Date().toISOString(),passed:true,observations},null,2)+'\n');
console.log('Public landing and authentication checks passed; secrets omitted.');
