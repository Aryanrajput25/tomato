#!/usr/bin/env node
import assert from 'node:assert/strict';
import {createHmac, randomUUID} from 'node:crypto';
import {mkdirSync, writeFileSync} from 'node:fs';

const base = process.env.API_URL;
const secret = process.env.PAYMENT_WEBHOOK_SECRET;
if (!base || !secret) throw Error('Set API_URL and PAYMENT_WEBHOOK_SECRET privately');
const label = process.env.SMOKE_LABEL || 'public-smoke';
if (!/^[a-zA-Z0-9_-]+$/.test(label)) throw Error('Invalid report label');
const report = {timestamp: new Date().toISOString(), base_url: base, scope: 'smoke only; not the required full evaluation', requests: [], passed: false};
const started = performance.now();
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
let actors, order, completed = false, streamTask;
const streamController = new AbortController();
const snapshots = [];

async function request(name, path, actor, body, expected = [200], headers = {}) {
  const tick = performance.now();
  try {
    const response = await fetch(base + path, {
      method: body === undefined ? 'GET' : 'POST',
      headers: {'Content-Type': 'application/json', ...(actor ? {Authorization: `Bearer ${actor.token}`} : {}), ...headers},
      ...(body === undefined ? {} : {body: JSON.stringify(body)}),
      signal: AbortSignal.timeout(20000)
    });
    report.requests.push({name, status: response.status, elapsed_ms: Math.round(performance.now() - tick)});
    assert.ok(expected.includes(response.status), `${name}: HTTP ${response.status}`);
    const text = await response.text();
    return /(?:\/|\+)json(?:;|$)/i.test(response.headers.get('content-type') || '') ? JSON.parse(text) : text;
  } catch (error) {
    if (!report.requests.some(x => x.name === name)) report.requests.push({name, failure_type: error.name, elapsed_ms: Math.round(performance.now() - tick)});
    throw error;
  }
}

async function stream() {
  const response = await fetch(`${base}/api/orders/${order.id}/track`, {headers: {Authorization: `Bearer ${actors.customers[0].token}`}, signal: streamController.signal});
  assert.equal(response.status, 200, 'SSE HTTP status');
  assert.ok(response.headers.get('content-type')?.includes('text/event-stream'), 'SSE content type');
  const reader = response.body.getReader();
  let pending = '';
  const decoder = new TextDecoder();
  while (true) {
    const chunk = await reader.read();
    if (chunk.done) break;
    pending += decoder.decode(chunk.value, {stream: true}).replaceAll('\r\n', '\n');
    const frames = pending.split('\n\n');
    pending = frames.pop();
    for (const frame of frames) {
      const data = frame.split('\n').filter(x => x.startsWith('data:')).map(x => x.slice(5).trimStart()).join('\n');
      if (data) snapshots.push(JSON.parse(data));
    }
  }
}

async function waitUntil(test, milliseconds, message) {
  const deadline = performance.now() + milliseconds;
  while (performance.now() < deadline) {
    if (test()) return;
    if (report.sse_failure_type) throw Error('SSE transport failed');
    await sleep(100);
  }
  throw Error(message);
}

try {
  const health = await request('dependency_health', '/actuator/health');
  assert.equal(health.status, 'UP', 'Full dependency health');
  assert.equal((await request('readiness', '/actuator/health/readiness')).status, 'UP');
  await request('swagger', '/docs');
  const schema = await request('openapi', '/v3/api-docs');
  assert.ok(schema.paths?.['/api/orders'], 'OpenAPI order contract');
  await request('anonymous_admin_denied', '/api/ops/delays', null, undefined, [401]);
  actors = await request('actor_provisioning', '/api/eval/actors', null, {riders: 2, restaurants: 1, customers: 2, near: {lat: 12.91, lng: 77.51}, rider_capacity: 2}, [201]);
  assert.equal(actors.riders.length, 2);
  assert.equal(actors.restaurants.length, 1);
  assert.equal(actors.customers.length, 2);
  report.actor_counts = {riders: 2, restaurants: 1, customers: 2};
  await request('customer_admin_denied', '/api/ops/delays', actors.customers[0], undefined, [403]);
  order = await request('order_creation', '/api/orders', actors.customers[0], {restaurant_id: actors.restaurants[0].id, total: 250, delivery_location: {lat: 12.914, lng: 77.514}}, [201], {'Idempotency-Key': randomUUID()});
  report.order_id = order.id;
  await request('order_ownership_denied', `/api/orders/${order.id}`, actors.customers[1], undefined, [403]);
  await request('unsigned_payment_denied', '/api/payments/webhook', null, {}, [401]);
  const event = {id: randomUUID(), type: 'payment.succeeded', data: {order_id: order.id, amount: 250}};
  const timestamp = Math.floor(Date.now() / 1000);
  const signature = createHmac('sha256', secret).update(`${timestamp}.${JSON.stringify(event)}`).digest('hex');
  await request('signed_payment', '/api/payments/webhook', null, event, [200], {'X-Signature': `t=${timestamp},v1=${signature}`});
  await request('restaurant_acceptance', `/api/orders/${order.id}/status`, actors.restaurants[0], {status: 'ACCEPTED'});
  const readyAt = performance.now();
  await request('order_ready', `/api/orders/${order.id}/status`, actors.restaurants[0], {status: 'READY'});
  streamTask = stream().catch(error => {if (!streamController.signal.aborted) report.sse_failure_type = error.name;});
  await waitUntil(() => snapshots.length > 0, 20000, 'Initial SSE snapshot timed out');
  let selected, offer;
  const dispatchDeadline = performance.now() + 45000;
  while (!offer && performance.now() < dispatchDeadline) {
    for (const rider of actors.riders) {
      const response = await request('offer_poll', `/api/riders/${rider.id}/offers`, rider);
      const match = response.offers.find(x => x.order_id === order.id);
      if (match) { selected = rider; offer = match; break; }
    }
    if (!offer) await sleep(500);
  }
  assert.ok(offer, 'Asynchronous dispatch did not produce an offer');
  report.offer_observed_ms = Math.round(performance.now() - readyAt);
  await request('offer_acceptance', `/api/riders/${selected.id}/offers/${offer.offer_id}/accept`, selected, {});
  await request('rider_movement', `/api/riders/${selected.id}/location`, selected, {lat: 12.9111, lng: 77.5111});
  await waitUntil(() => snapshots.some(x => x.rider?.lat === 12.9111 && x.rider?.lng === 77.5111 && x.eta_seconds > 0), 20000, 'SSE did not deliver the live rider position and ETA');
  await request('pickup', `/api/orders/${order.id}/status`, selected, {status: 'PICKED_UP'});
  await request('delivery', `/api/orders/${order.id}/status`, selected, {status: 'DELIVERED'});
  completed = true;
  await waitUntil(() => snapshots.some(x => x.status === 'DELIVERED'), 20000, 'SSE did not deliver final order status');
  report.sse_snapshots = snapshots.length;
  report.live_location_eta_via_sse = true;
  report.delivered_status_via_sse = true;
  report.passed = true;
} catch (error) {
  report.failure_type = error.name;
  // Our assertion labels contain no response bodies, bearer tokens or credentials.
  report.failure = error.name === 'TimeoutError' ? 'HTTP request exceeded unchanged 20-second deadline' : error.message;
} finally {
  streamController.abort();
  if (streamTask) await streamTask;
  if (order && !completed) {
    try { await request('cleanup_cancel', `/api/orders/${order.id}/status`, actors.customers[0], {status: 'CANCELLED'}); }
    catch { report.cleanup_incomplete = true; }
  }
  report.elapsed_seconds = Math.round((performance.now() - started) / 10) / 100;
  mkdirSync('reports', {recursive: true});
  writeFileSync(`reports/${label}.json`, JSON.stringify(report, null, 2) + '\n');
  console.log(JSON.stringify({passed: report.passed, elapsed_seconds: report.elapsed_seconds, report: `reports/${label}.json`, ...(report.failure ? {failure: report.failure} : {})}));
}
if (!report.passed) process.exitCode = 1;
