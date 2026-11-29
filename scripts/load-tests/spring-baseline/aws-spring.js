import http from 'k6/http';
import { sleep } from 'k6';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import execution from 'k6/execution';
import { accountInputs, makeRoutes, makeSchedule, selectRoutes, validResponse } from './routes.mjs';

const mode = __ENV.BASELINE_MODE || 'vu';
const targetVUs = Number(__ENV.TARGET_VUS || 20);
const rate = Number(__ENV.REQUEST_RATE || 0);
if (!['vu', 'fixed', 'idle'].includes(mode)) throw Error('Unsupported baseline mode');
if (mode === 'vu' && ![20, 50, 100].includes(targetVUs)) throw Error('Unsupported baseline VU count');
if (mode === 'fixed' && ![5, 10, 15, 20, 30].includes(rate)) throw Error('Unsupported fixed request rate');
const accounts = accountInputs(JSON.parse(open(__ENV.FIXTURE_FILE)), open(__ENV.TOKEN_FILE), targetVUs);
const ingress = __ENV.INGRESS || 'production';
if (!['production', 'rolling'].includes(ingress)) throw Error('Unsupported Spring ingress');
const origin = __ENV.TARGET_ORIGIN || (ingress === 'rolling' ? 'https://api-rolling.catchhole.com' : 'https://api.catchhole.com');
if (!/^https:\/\/[a-z0-9.-]+(?::[0-9]+)?$/i.test(origin)) throw Error('Expected an explicit HTTPS origin');
const warmupMs = 120000;
const measureMs = 600000;
const fixedDurationMs = 300000;
const utf8Bytes = text => encodeURIComponent(text).replace(/%[0-9A-F]{2}/g, 'x').length;
const routesFor = account => selectRoutes(
  makeRoutes(account.fixture, text => crypto.sha256(text, 'hex'), utf8Bytes), __ENV.ROUTE_MIX || 'all');
let schedule; // Each VU has its own JS runtime and a fixed account.

const scenario = mode === 'fixed' ? {
  executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration: fixedDurationMs + 'ms',
  preAllocatedVUs: rate * 5 + 2, maxVUs: rate * 5 + 2, gracefulStop: '7s',
} : mode === 'idle' ? {
  executor: 'shared-iterations', vus: 1, iterations: 18 * 30, maxDuration: '60m', gracefulStop: '7s',
} : {
  executor: 'ramping-vus', startVUs: 1,
  stages: [{duration:'2m',target:targetVUs},{duration:'10m',target:targetVUs}], gracefulStop:'7s',
};
export const options = {
  scenarios: {baseline: scenario}, maxRedirects: 0, userAgent: 'CatchHole-AWS-Baseline/1',
  setupTimeout: accounts.length === 1 ? '115s' : '12m',
  systemTags: ['name','method','status','scenario'],
};

function log(fields) { console.log('BASELINE ' + JSON.stringify(fields)); }

function sample(account, route, phase, iteration, started) {
  const logicalId = __ENV.RUN_ID + '-' + phase + '-' + iteration;
  const labels = {phase, route:route.name, started, iteration, vu:__VU, logicalId, accountSlot:account.slot};
  if (phase !== 'preflight') {
    labels.activeVUs = execution.instance.vusActive;
    labels.scenarioStartMs = execution.scenario.startTime;
  }
  log({...labels, event:'start'});
  const response = http.get(origin + route.path, {
    headers: {Authorization:'Bearer ' + account.token, Accept:'application/json',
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
  if (!__ENV.GENERATOR_REGION || !/^[a-z0-9][a-z0-9-]{0,47}$/.test(__ENV.RUN_ID || '')) {
    throw Error('Run through the baseline launcher');
  }
  const minimumRemainingMs = mode === 'idle' ? 20 * 60000 : 15 * 60000;
  let expiresFirst = Infinity;
  for (const account of accounts) {
    const claims = JSON.parse(encoding.b64decode(account.token.split('.')[1], 'rawurl', 's'));
    if (String(claims.sub) !== String(account.fixture.memberId) || !Number.isFinite(claims.exp) ||
        claims.exp * 1000 < Date.now() + minimumRemainingMs) throw Error('Check test member and token expiry');
    expiresFirst = Math.min(expiresFirst, claims.exp * 1000);
  }
  let iteration = 0;
  for (const account of accounts) {
    const routes = routesFor(account);
    if (account.slot === 1) log({event:'catalog', routes:routes.map(r => r.name)});
    const names = routes.map(route => route.name);
    const priority = ['member', 'work'].filter(name => names.includes(name));
    const ordered = [...priority, ...names.filter(name => !priority.includes(name))];
    for (const name of ordered) {
      if (!sample(account, routes.find(r => r.name === name), 'preflight', iteration++, Date.now())) {
        execution.test.abort('Preflight failed: ' + name);
        return;
      }
    }
  }
  if (expiresFirst < Date.now() + minimumRemainingMs) throw Error('Check test member and token expiry');
}

export default function () {
  const started = Date.now();
  const elapsed = started - execution.scenario.startTime;
  if (mode === 'vu' && elapsed >= warmupMs + measureMs) return;
  const phase = mode === 'vu' && elapsed < warmupMs ? 'warmup' : 'measure';
  const iteration = execution.scenario.iterationInTest;
  // k6 can dispatch an iteration at the inclusive end of the scheduler window.
  if (mode === 'fixed' && (elapsed >= fixedDurationMs || iteration >= rate * fixedDurationMs / 1000)) return;
  const account = accounts.length === 1 ? accounts[0] : accounts[execution.vu.idInTest - 1];
  if (!schedule) {
    const routes = routesFor(account);
    schedule = mode === 'idle' ? routes : makeSchedule(routes);
  }
  sample(account, schedule[iteration % schedule.length], phase, iteration, started);
  if (mode !== 'fixed') sleep(1);
}


// k6's HTTP counter is independent of the per-request event journal.
export function handleSummary(data) {
  const finish = {event:'finish', finished:Date.now(), httpRequests:data.metrics.http_reqs?.values.count || 0,
    droppedIterations:data.metrics.dropped_iterations?.values.count || 0};
  return {stdout:'BASELINE ' + JSON.stringify(finish) + '\n'};
}
