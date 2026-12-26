#!/usr/bin/env node
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
const base=process.env.API_URL||'http://localhost:8080';
if(!process.env.ADMIN_CREDENTIALS_FILE)throw Error('Set ADMIN_CREDENTIALS_FILE to an ignored private JSON file containing email/password');
const credentials=JSON.parse(readFileSync(process.env.ADMIN_CREDENTIALS_FILE,'utf8'));
async function req(path,actor,body){const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json',...(actor?{Authorization:`Bearer ${actor.token}`} :{}),...(path==='/api/orders'?{'Idempotency-Key':randomUUID()}: {})},...(body===undefined?{}:{body:JSON.stringify(body)})});return {status:r.status,body:await r.json()};}
const admin=await req('/api/auth/login',null,credentials);assert.equal(admin.status,200);assert.equal(admin.body.role,'ADMIN');
const user=await req('/api/auth/register',null,{email:`audit-${randomUUID()}@example.test`,password:randomUUID()});assert.equal(user.status,201);assert.equal(user.body.role,'CUSTOMER');
const actors=await req('/api/eval/actors',null,{riders:0,restaurants:1,customers:0,near:{lat:12.9716,lng:77.5946}});assert.equal(actors.status,201);
const order=await req('/api/orders',user.body,{restaurant_id:actors.body.restaurants[0].id,total:250,delivery_location:{lat:12.975,lng:77.599}});assert.equal(order.status,201);
const denied=await req('/api/ops/delays',user.body);assert.equal(denied.status,403);const unauth=await req('/api/ops/delays');assert.equal(unauth.status,401);
let cursor='',found=false;for(let page=0;page<100&&!found;page++){const delays=await req('/api/ops/delays?limit=100&cursor='+cursor,admin.body);assert.equal(delays.status,200);const row=delays.body.orders.find(o=>o.id===order.body.id);if(row){assert.equal(row.delay_reason,'PAYMENT_PENDING');found=true;}if(!delays.body.has_more)break;cursor=delays.body.next_cursor;}assert.ok(found,'Expected grounded unpaid-order delay');
await req(`/api/orders/${order.body.id}/status`,user.body,{status:'CANCELLED'});
const report={admin_login_status:admin.status,public_registration_status:user.status,admin_access_status:200,ordinary_user_status:denied.status,unauthenticated_status:unauth.status,observed_delay_reason:'PAYMENT_PENDING',timestamp:new Date().toISOString()};mkdirSync('reports',{recursive:true});writeFileSync('reports/docker-ops.json',JSON.stringify(report,null,2)+'\n');console.log(report);
