// Optional diagnostic preload: node --import ./scripts/observe-fetch.mjs scripts/simulate.mjs ...
// Observes timing only. Does not change requests, deadlines, concurrency or evaluator results.
import {writeFileSync} from 'node:fs';
const original = globalThis.fetch;
const start = Date.now(), pending = new Map(), groups = new Map();
let sequence = 0;
const route = value => new URL(String(value)).pathname.replace(/[a-f0-9]{8}-[a-f0-9-]{27}/gi, ':id');
const file = process.env.FETCH_TRACE_FILE;
function snapshot() {
  const out = {timestamp: new Date().toISOString(), elapsed_seconds: (Date.now()-start)/1000,
    groups: Object.fromEntries([...groups].map(([key,g]) => {
      const times = [...g.times].sort((a,b)=>a-b);
      return [key,{started:g.started,completed:g.completed,failures:g.failures,statuses:g.statuses,
        p50_ms:times[Math.floor(times.length*.5)]??null,p95_ms:times[Math.floor(times.length*.95)]??null,max_ms:times.at(-1)??null}];
    })), pending: [...pending.values()].map(p=>({route:p.route,age_ms:Date.now()-p.at}))};
  if(file) writeFileSync(file,JSON.stringify(out,null,2)+'\n');
}
globalThis.fetch = async (...args) => {
  let path = route(args[0]);
  if(path.endsWith('/status') && typeof args[1]?.body === 'string') {
    try { const status = JSON.parse(args[1].body).status;
      if(['ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED'].includes(status)) path += ` [${status}]`;
    } catch {}
  }
  const key = `${args[1]?.method||'GET'} ${path}`;
  const g = groups.get(key)||{started:0,completed:0,failures:0,statuses:{},times:[]};
  groups.set(key,g);g.started++;
  const id=++sequence,at=Date.now();pending.set(id,{route:key,at});
  try {const r=await original(...args);g.statuses[r.status]=(g.statuses[r.status]||0)+1;return r;}
  catch(e){g.failures++;throw e;}
  finally{g.completed++;g.times.push(Date.now()-at);pending.delete(id);}
};
setInterval(snapshot,5000).unref();
process.on('exit',snapshot);
