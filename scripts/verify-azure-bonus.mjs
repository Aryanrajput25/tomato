import assert from 'node:assert/strict';
import {createHmac,randomUUID} from 'node:crypto';
import {writeFileSync} from 'node:fs';
const base='https://tomato-aryan.indiasouthcentral.cloudapp.azure.com',secret=process.env.PAYMENT_WEBHOOK_SECRET,sleep=ms=>new Promise(r=>setTimeout(r,ms));
const steps=[];
async function api(path,a,body,status=200,headers={}){
 const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json',...(a?{Authorization:'Bearer '+a.token}:{}),...headers},...(body===undefined?{}:{body:JSON.stringify(body)}),signal:AbortSignal.timeout(20000)});const b=await r.json();assert.equal(r.status,status,path);return b;
}
const a=await api('/api/eval/actors',null,{riders:1,restaurants:1,customers:1,near:{lat:1,lng:1},rider_capacity:2},201),r=a.riders[0],c=a.customers[0],restaurant=a.restaurants[0];
await api(`/api/riders/${r.id}/location`,r,{lat:1.055,lng:1});
const orders=[];
for(let n=0;n<2;n++){
 const o=await api('/api/orders',c,{restaurant_id:restaurant.id,total:250,delivery_location:{lat:1.001+n*.0002,lng:1.001} },201,{'Idempotency-Key':randomUUID()});
 const event={id:randomUUID(),type:'payment.succeeded',data:{order_id:o.id,amount:250}},raw=JSON.stringify(event),t=Math.floor(Date.now()/1000);
 await api('/api/payments/webhook',null,event,200,{'X-Signature':`t=${t},v1=${createHmac('sha256',secret).update(`${t}.${raw}`).digest('hex')}`});
 await api(`/api/orders/${o.id}/status`,restaurant,{status:'ACCEPTED'});orders.push(o);
}
await Promise.all(orders.map(o=>api(`/api/orders/${o.id}/status`,restaurant,{status:'READY'})));
let offers=[];const until=Date.now()+15000;
while(Date.now()<until){offers=(await api(`/api/riders/${r.id}/offers`,r)).offers.filter(f=>orders.some(o=>o.id===f.order_id));if(offers.length===2)break;await sleep(100);}
assert.equal(offers.length,2,'Surge must expand beyond 5 km to the rider 6.12 km away, with two compatible reservations');
for(const f of offers)await api(`/api/riders/${r.id}/offers/${f.offer_id}/accept`,r,{});
const snapshots=await Promise.all(orders.map(o=>api(`/api/orders/${o.id}`,c)));
assert.ok(snapshots.every(o=>o.rider_id===r.id&&o.eta_seconds>0));
for(const o of orders){await api(`/api/orders/${o.id}/status`,r,{status:'PICKED_UP'});await api(`/api/orders/${o.id}/status`,r,{status:'DELIVERED'});}
const q=await api('/api/eval/actors',null,{riders:1,restaurants:0,customers:0,near:{lat:80,lng:-170},rider_capacity:1},201),limited=q.riders[0];
const second=Math.floor(Date.now()/1000)%60;if(second>45)await sleep((61-second)*1000);
let limitedCount=0,success=0,retryAfter=false;
for(let start=0;start<125;start+=5)await Promise.all(Array.from({length:5},async()=>{
 const response=await fetch(`${base}/api/riders/${limited.id}/location`,{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+limited.token},body:JSON.stringify({lat:80,lng:-170}),signal:AbortSignal.timeout(20000)});
 if(response.status===429){limitedCount++;retryAfter ||= Number(response.headers.get('retry-after'))>0;}else{assert.equal(response.status,200);success++;}await response.text();
}));
assert.ok(limitedCount>0&&retryAfter,'Genuine configured rate limit must reject excess calls with Retry-After');
writeFileSync('reports/azure-bonus.json',JSON.stringify({timestamp:new Date().toISOString(),passed:true,route_aware_batching:{orders:orders.map(o=>o.id),rider_id:r.id,capacity:2,simultaneous_reservations:2,assigned_to_same_rider:true,eta_seconds:snapshots.map(o=>o.eta_seconds),delivered:2},surge:{base_radius_km:5,rider_distance_km:6.116,offers_beyond_base_radius:2},rate_limit:{attempts:125,success,status_429:limitedCount,retry_after_present:retryAfter}},null,2)+'\n');
console.log('Public route batching, surge expansion and configured rate limiting passed.');
