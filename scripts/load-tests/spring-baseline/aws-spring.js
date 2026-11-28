import http from 'k6/http';
import { sleep } from 'k6';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import execution from 'k6/execution';
import { makeRoutes, makeSchedule, validResponse } from './routes.mjs';

const fixture = JSON.parse(open(__ENV.FIXTURE_FILE));
const token = open(__ENV.TOKEN_FILE).trim();
const claims = JSON.parse(encoding.b64decode(token.split('.')[1], 'rawurl', 's'));
const origin = 'https://api.catchhole.com';
const warmupMs = 120000;
const measureMs = 600000;
const utf8Bytes = text => encodeURIComponent(text).replace(/%[0-9A-F]{2}/g, 'x').length;
const routes = makeRoutes(fixture, text => crypto.sha256(text, 'hex'), utf8Bytes);
const schedule = makeSchedule(routes);

export const options = {
  scenarios: { baseline: { executor: 'ramping-vus', startVUs: 1,
    stages: [{duration:'2m',target:20},{duration:'10m',target:20}], gracefulStop:'7s' } },
  maxRedirects: 0, userAgent: 'CatchHole-AWS-Baseline/1', setupTimeout: '115s',
  systemTags: ['name','method','status','scenario'],
};

function log(fields) { console.log('BASELINE ' + JSON.stringify(fields)); }

function sample(route, phase, iteration, started) {
  const logicalId = __ENV.RUN_ID + '-' + phase + '-' + iteration;
  const labels = {phase, route:route.name, started, iteration, vu:__VU, logicalId};
  if (phase !== 'preflight') {
    labels.activeVUs = execution.instance.vusActive;
    labels.scenarioStartMs = execution.scenario.startTime;
  }
  log({...labels, event:'start'});
  const response = http.get(origin + route.path, {
    headers: {Authorization:'Bearer ' + token, Accept:'application/json',
      'X-Request-Id':logicalId},
    tags: {name:route.name}, timeout:'5s', redirects:0,
  });
  const finished = Date.now();
  let payload;
  try { payload = response.json(); } catch { payload = null; }
  const ok = validResponse(route, response.status, payload);
  const serverId = response.headers['X-Request-Id'] || response.headers['X-Request-ID'];
  const serverRequestId = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(serverId) ? serverId : null;
  const bodyBytes = typeof response.body === 'string' ? utf8Bytes(response.body) : null;
  log({...labels, event:'end', finished, elapsed:finished-started, status:response.status, serverRequestId, bodyBytes,
    ok, errorCode:response.error_code || 0, httpMs:response.timings.duration,
    connectMs:response.timings.connecting, tlsMs:response.timings.tls_handshaking});
  return ok;
}

export function setup() {
  if (__ENV.GENERATOR_REGION !== 'ap-northeast-2' || !/^[a-z0-9][a-z0-9-]{0,47}$/.test(__ENV.RUN_ID || '')) {
    throw Error('Run through the AWS baseline launcher');
  }
  if (String(claims.sub) !== String(fixture.memberId) || !Number.isFinite(claims.exp) ||
      claims.exp * 1000 < Date.now() + 15 * 60000) throw Error('Check test member and token expiry');
  // Check the authenticated owner and work before reaching any per-account initialization path.
  const ordered = ['member','work', ...routes.map(r => r.name).filter(n => n !== 'member' && n !== 'work')];
  log({event:'catalog', routes:routes.map(r => r.name)});
  for (const [i,name] of ordered.entries()) {
    if (!sample(routes.find(r => r.name === name), 'preflight', i, Date.now())) {
      execution.test.abort('Preflight failed: ' + name);
      return;
    }
  }
}

export default function () {
  const started = Date.now();
  const elapsed = started - execution.scenario.startTime;
  if (elapsed >= warmupMs + measureMs) return;
  const phase = elapsed < warmupMs ? 'warmup' : 'measure';
  const iteration = execution.scenario.iterationInTest;
  sample(schedule[iteration % schedule.length], phase, iteration, started);
  sleep(1);
}


// k6's HTTP counter is independent of the per-request event journal.
export function handleSummary(data) {
  const finish = {event:'finish', finished:Date.now(), httpRequests:data.metrics.http_reqs?.values.count || 0};
  return {stdout:'BASELINE ' + JSON.stringify(finish) + '\n'};
}
