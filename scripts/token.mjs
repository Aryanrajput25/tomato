#!/usr/bin/env node
// Provision the matching users row first; tokens for nonexistent actors are rejected.
import {createHmac} from 'node:crypto';
const [id,role]=process.argv.slice(2),secret=process.env.JWT_SECRET;
if(!id||!['CUSTOMER','RESTAURANT','RIDER','ADMIN'].includes(role)||!secret||Buffer.byteLength(secret)<32)throw Error('Usage: JWT_SECRET=... node scripts/token.mjs USER_ID ROLE');
const encode=x=>Buffer.from(JSON.stringify(x)).toString('base64url'),now=Math.floor(Date.now()/1000);
const data=encode({alg:'HS256',typ:'JWT'})+'.'+encode({iss:'tomato',sub:id,role,iat:now,exp:now+86400});
process.stdout.write(data+'.'+createHmac('sha256',secret).update(data).digest('base64url')+'\n');
