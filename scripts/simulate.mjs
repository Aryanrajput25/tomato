#!/usr/bin/env node
import {createHmac,randomUUID} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import {writeFileSync,mkdirSync} from 'node:fs';
const options=Object.fromEntries(process.argv.slice(2).map(v=>v.replace(/^--/,'').split('=')));
const base=options.url||'http://localhost:8080',n=Number(options.orders||300),duration=Number(options.duration||120),secret=process.env.PAYMENT_WEBHOOK_SECRET;
if(!secret)throw Error('Set PAYMENT_WEBHOOK_SECRET');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const failures=[],orders=new Map(),latencies=[],assignments=new Map();let trackingEvents=0,requestFailures=0,critical=0,running=true;
const started=Date.now();
async function api(path,actor,body,extra={}){
 const raw=body===undefined?undefined:JSON.stringify(body);let r;try{r=await fetch(base+path,{method:raw?'POST':'GET',headers:{'Content-Type':'application/json',...(actor?{Authorization:`Bearer ${actor.token}`} :{}),...extra},...(raw?{body:raw}:{}),signal:AbortSignal.timeout(20000)});}catch(e){requestFailures++;failures.push({path,message:e.message});throw e;}let result;try{result=await r.json();}catch{result={};}
 if(!r.ok){requestFailures++;failures.push({path,status:r.status,code:result.error?.code});throw Error(`${r.status} ${path}: ${JSON.stringify(result)}`);}return result;
}
const actors=await api('/api/eval/actors',null,{riders:100,restaurants:10,customers:100,near:{lat:12.9716,lng:77.5946},rider_capacity:Number(options.capacity||2)});
const byRestaurant=new Map(actors.restaurants.map(r=>[r.id,r]));const controllers=[];const deliveries=[];
async function track(id,customer){const controller=new AbortController();controllers.push(controller);try{const r=await fetch(`${base}/api/orders/${id}/track`,{headers:{Authorization:`Bearer ${customer.token}`},signal:controller.signal});if(!r.ok)throw Error(`SSE ${r.status}`);const reader=r.body.getReader();let pending='';while(running){const chunk=await reader.read();if(chunk.done)break;pending+=new TextDecoder().decode(chunk.value);const parts=pending.split('\n\n');pending=parts.pop();trackingEvents+=parts.filter(x=>x.includes('data:')).length;}}catch(e){if(!controller.signal.aborted)failures.push({path:'SSE',message:e.message});}}
function point(index,t){return {lat:12.9716+.002*Math.sin(index+t/10000),lng:77.5946+.002*Math.cos(index+t/10000)};}
async function move(){await Promise.all(actors.riders.map(async(r,i)=>{try{await api(`/api/riders/${r.id}/location`,r,point(i,Date.now()));}catch{}}));}
async function deliver(rider,offer){
 try{
  const assigned=await api(`/api/riders/${rider.id}/offers/${offer.offer_id}/accept`,rider,{});
  if(assignments.has(offer.order_id)&&assignments.get(offer.order_id)!==rider.id){critical++;throw Error('Double assignment observed');}
  assignments.set(offer.order_id,rider.id);const local=orders.get(offer.order_id);if(local&&!local.assigned){local.assigned=true;latencies.push(Date.now()-local.readyAt);}
  await sleep(700);await api(`/api/orders/${offer.order_id}/status`,rider,{status:'PICKED_UP'});await sleep(1300);await api(`/api/orders/${offer.order_id}/status`,rider,{status:'DELIVERED'});if(local)local.delivered=true;
 }catch(e){failures.push({path:'delivery',message:e.message});}
}
const seenOffers=new Set();
async function ridersLoop(){let nextMove=0;while(running){const tick=Date.now();if(tick>=nextMove){await move();nextMove=tick+5000;}
 await Promise.all(actors.riders.map(async rider=>{try{const result=await api(`/api/riders/${rider.id}/offers`,rider);for(const offer of result.offers)if(!seenOffers.has(offer.offer_id)){seenOffers.add(offer.offer_id);deliveries.push(deliver(rider,offer));}}catch{}}));await sleep(Math.max(0,600-(Date.now()-tick)));}}
const loop=ridersLoop();
try{
 await move();const createStarted=Date.now();
 for(let i=0;i<n;i++){
  const customer=actors.customers[i%actors.customers.length],restaurant=actors.restaurants[i%actors.restaurants.length];
  try{
   const order=await api('/api/orders',customer,{restaurant_id:restaurant.id,total:250,delivery_location:{lat:12.976+(i%3)*.0001,lng:77.598}},{'Idempotency-Key':randomUUID()});
   const event={id:randomUUID(),type:'payment.succeeded',data:{order_id:order.id,amount:250}};const raw=JSON.stringify(event),t=Math.floor(Date.now()/1000);await api('/api/payments/webhook',null,event,{'X-Signature':`t=${t},v1=${createHmac('sha256',secret).update(`${t}.${raw}`).digest('hex')}`});
   await api(`/api/orders/${order.id}/status`,restaurant,{status:'ACCEPTED'});orders.set(order.id,{readyAt:Date.now(),createdAt:Date.parse(order.created_at),customer,restaurant});await api(`/api/orders/${order.id}/status`,restaurant,{status:'READY'});if(i<10)void track(order.id,customer);
  }catch(e){failures.push({path:'create-flow',message:e.message});}
  await sleep(Math.max(0,createStarted+(i+1)*duration*1000/n-Date.now()));
 }
 const deadline=Date.now()+90000;
 while(Date.now()<deadline&&[...orders.values()].some(o=>!o.delivered))await sleep(1000);
}finally{running=false;controllers.forEach(c=>c.abort());await loop;await Promise.allSettled(deliveries);}
const ids=[...orders.keys()];if(ids.some(id=>! /^[a-f0-9-]{36}$/.test(id)))throw Error('Invalid order IDs');
let audit=null;
if(options['audit-compose']==='true'){
 const list=ids.map(id=>`'${id}'`).join(',')||"''";
 const query=`SELECT 'capacity_violations',COUNT(*) FROM riders WHERE reserved<0 OR active<0 OR reserved+active>capacity; SELECT 'duplicate_assignments',COUNT(*) FROM (SELECT order_id FROM assignments WHERE order_id IN (${list}) GROUP BY order_id HAVING COUNT(*)>1) x; SELECT 'db_assignments',COUNT(*) FROM assignments WHERE order_id IN (${list}); SELECT 'db_deliveries',COUNT(*) FROM orders WHERE id IN (${list}) AND status='DELIVERED'; SELECT 'counter_mismatches',COUNT(*) FROM riders r WHERE reserved<>(SELECT COALESCE(SUM(units),0) FROM offers f WHERE f.rider_id=r.id AND state='PENDING') OR active<>(SELECT COALESCE(SUM(units),0) FROM assignments a WHERE a.rider_id=r.id AND released=FALSE);`;
 const output=execFileSync('docker',['compose','--env-file','.env.example','exec','-T','mysql','sh','-c','MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u"$MYSQL_USER" "$MYSQL_DATABASE" -N -B -e "$1"','audit',query],{encoding:'utf8'});audit=Object.fromEntries(output.trim().split('\n').map(row=>{const [key,value]=row.split('\t');return [key,Number(value)];}));critical+=audit.capacity_violations+audit.duplicate_assignments+audit.counter_mismatches;
}
latencies.sort((a,b)=>a-b);const percentile=p=>latencies.length?latencies[Math.min(latencies.length-1,Math.floor(p*latencies.length))]:null;
const timestamps=[...orders.values()].map(o=>o.createdAt).filter(Number.isFinite);const creationWindow=timestamps.length?(Math.max(...timestamps)-Math.min(...timestamps))/1000:null;
const report={creation_window_seconds_observed:creationWindow,scenario:{orders:n,riders:100,creation_window_seconds:duration},elapsed_seconds:(Date.now()-started)/1000,created:orders.size,assigned:assignments.size,delivered:[...orders.values()].filter(o=>o.delivered).length,failed_requests:requestFailures,critical_invariant_violations:critical,dispatch_latency_ms:{p50:percentile(.5),p95:percentile(.95),p99:percentile(.99)},tracking_events:trackingEvents,database_audit:audit,failures};
mkdirSync('reports',{recursive:true});const file=`reports/simulator-${n}.json`;writeFileSync(file,JSON.stringify(report,null,2)+'\n');console.log(JSON.stringify(report,null,2));
if(critical||creationWindow===null||creationWindow>duration||orders.size!==n||report.delivered!==n||failures.length||!trackingEvents)process.exitCode=1;
