#!/usr/bin/env node
import assert from 'node:assert/strict';
import {createHmac,randomUUID} from 'node:crypto';
import {mkdirSync,writeFileSync} from 'node:fs';
const base=process.env.API_URL||'http://localhost:8082',secret=process.env.PAYMENT_WEBHOOK_SECRET;
if(!secret)throw Error('Set PAYMENT_WEBHOOK_SECRET; the backend loads AI credentials separately');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
async function api(path,actor,body,headers={}){
 const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json',...(actor?{Authorization:`Bearer ${actor.token}`} :{}),...headers},...(body===undefined?{}:{body:JSON.stringify(body)}),signal:AbortSignal.timeout(35000)});const data=await r.json();assert.ok(r.ok,`${path}: ${r.status} ${data.error?.code}`);return data;
}
const a=await api('/api/eval/actors',null,{riders:2,restaurants:1,customers:2,near:{lat:12.9,lng:77.5},rider_capacity:2});
const customer=a.customers[0],restaurant=a.restaurants[0];
async function create(){return api('/api/orders',customer,{restaurant_id:restaurant.id,total:250,delivery_location:{lat:12.908,lng:77.506}},{'Idempotency-Key':randomUUID()});}
const o=await create();const event={id:randomUUID(),type:'payment.succeeded',data:{order_id:o.id,amount:250}},raw=JSON.stringify(event),t=Math.floor(Date.now()/1000);
await api('/api/payments/webhook',null,event,{'X-Signature':`t=${t},v1=${createHmac('sha256',secret).update(`${t}.${raw}`).digest('hex')}`});
for(const status of ['ACCEPTED','READY'])await api(`/api/orders/${o.id}/status`,restaurant,{status});
let offer,rider;for(let n=0;n<100&&!offer;n++){for(const r of a.riders){const result=await api(`/api/riders/${r.id}/offers`,r);if(result.offers[0]){offer=result.offers[0];rider=r;break;}}if(!offer)await sleep(100);}assert.ok(offer,'No dispatch offer');
await api(`/api/riders/${rider.id}/offers/${offer.offer_id}/accept`,rider,{});await api(`/api/riders/${rider.id}/location`,rider,{lat:12.9031,lng:77.5022});
const observations=[];
for(const question of ['Where is my order?','Why is it late?']){
 const answer=await api('/api/support/ask',customer,{order_id:o.id,question});
 assert.equal(answer.mode,'ai_tool_call',`Expected actual AI exchange; got ${answer.mode} with ${answer.provider_request_ids?.length||0} provider response IDs`);assert.equal(answer.tool_calls.length,1);assert.equal(answer.tool_calls[0].arguments.order_id,o.id);assert.equal(answer.status,'READY');assert.equal(answer.rider.lat,12.9031);assert.ok(answer.answer.includes('12.9031'));assert.ok(answer.answer.includes('77.5022'));assert.ok(answer.eta_seconds>0);assert.equal(answer.provider_request_ids.length,2);
 observations.push({question,mode:answer.mode,status:answer.status,eta_seconds:answer.eta_seconds,delay_reason:answer.delay_reason,rider:answer.rider,tool_calls:answer.tool_calls,provider_request_ids:answer.provider_request_ids,answer:answer.answer});
}
const unpaid=await create(),pending=await api('/api/support/ask',customer,{order_id:unpaid.id,question:'Why is this order late?'});assert.equal(pending.mode,'ai_tool_call');assert.equal(pending.delay_reason,'PAYMENT_PENDING');observations.push({question:'Why is the unpaid order late?',mode:pending.mode,status:pending.status,delay_reason:pending.delay_reason,tool_calls:pending.tool_calls,provider_request_ids:pending.provider_request_ids});
const denied=await fetch(base+'/api/support/ask',{method:'POST',headers:{Authorization:`Bearer ${a.customers[1].token}`,'Content-Type':'application/json'},body:JSON.stringify({order_id:o.id,question:'Where is this other customer order?'})});assert.equal(denied.status,403);
for(const status of ['PICKED_UP','DELIVERED'])await api(`/api/orders/${o.id}/status`,rider,{status});await api(`/api/orders/${unpaid.id}/status`,customer,{status:'CANCELLED'});
const report={provider:'Groq',base_url:'https://api.groq.com/openai/v1',model:process.env.AI_MODEL,timestamp:new Date().toISOString(),actual_provider_responses:observations.reduce((n,o)=>n+o.provider_request_ids.length,0),unauthorized_status:denied.status,observations};mkdirSync('reports',{recursive:true});writeFileSync(`reports/${process.env.AI_REPORT_LABEL||'live-ai'}.json`,JSON.stringify(report,null,2)+'\n');console.log(JSON.stringify(report,null,2));
