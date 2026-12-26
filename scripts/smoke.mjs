#!/usr/bin/env node
import assert from 'node:assert/strict';
import {createHmac,randomUUID} from 'node:crypto';
import {writeFileSync,mkdirSync} from 'node:fs';
const base=process.env.API_URL||'http://localhost:8080',secret=process.env.PAYMENT_WEBHOOK_SECRET;
if(!secret)throw Error('Set PAYMENT_WEBHOOK_SECRET');
async function api(path,actor,body,headers={}){const raw=body===undefined?undefined:JSON.stringify(body);const r=await fetch(base+path,{method:raw?'POST':'GET',headers:{'Content-Type':'application/json',...(actor?{Authorization:`Bearer ${actor.token}`} :{}),...headers},...(raw?{body:raw}:{}),signal:AbortSignal.timeout(15000)});assert.ok(r.ok,`${r.status} ${path}: ${await (!r.ok?r.text():Promise.resolve(''))}`);return r.json();}
const health=await api('/actuator/health'),spec=await api('/v3/api-docs');assert.ok(spec.paths['/api/orders']);
const a=await api('/api/eval/actors',null,{riders:1,restaurants:1,customers:1,near:{lat:12.9716,lng:77.5946},rider_capacity:2}),rider=a.riders[0],restaurant=a.restaurants[0],customer=a.customers[0];
const order=await api('/api/orders',customer,{restaurant_id:restaurant.id,total:250,delivery_location:{lat:12.976,lng:77.598}},{'Idempotency-Key':randomUUID()});
const event={id:randomUUID(),type:'payment.succeeded',data:{order_id:order.id,amount:250}},t=Math.floor(Date.now()/1000),raw=JSON.stringify(event);
await api('/api/payments/webhook',null,event,{'X-Signature':`t=${t},v1=${createHmac('sha256',secret).update(`${t}.${raw}`).digest('hex')}`});
for(const status of ['ACCEPTED','READY'])await api(`/api/orders/${order.id}/status`,restaurant,{status});
let offer;const end=Date.now()+10000;while(Date.now()<end&&!offer){offer=(await api(`/api/riders/${rider.id}/offers`,rider)).offers[0];if(!offer)await new Promise(r=>setTimeout(r,100));}assert.ok(offer,'No offer within 10 seconds');
await api(`/api/riders/${rider.id}/offers/${offer.offer_id}/accept`,rider,{});
await api(`/api/riders/${rider.id}/location`,rider,{lat:12.973,lng:77.596});
for(const status of ['PICKED_UP','DELIVERED'])await api(`/api/orders/${order.id}/status`,rider,{status});
const result=await api(`/api/orders/${order.id}`,customer);assert.equal(result.status,'DELIVERED');
const support=await api('/api/support/ask',customer,{order_id:order.id,question:'Where is my order?'});assert.equal(support.status,'DELIVERED');
const report={health:health.status,openapi_paths:Object.keys(spec.paths).length,order_lifecycle:result.status,ai_mode:support.mode,timestamp:new Date().toISOString()};mkdirSync('reports',{recursive:true});writeFileSync('reports/docker-smoke.json',JSON.stringify(report,null,2)+'\n');console.log(report);
