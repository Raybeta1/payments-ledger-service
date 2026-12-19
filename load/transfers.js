// k6 load test: concurrent idempotent transfers.
//
//   k6 run -e BASE_URL=http://localhost:8080 -e VUS=50 -e DURATION=60s load/transfers.js
//
// Requires the dev token endpoint (DEV_TOKEN_ENDPOINT=true). Each virtual
// user gets its own identity and two funded accounts, and moves money back
// and forth between them with a fresh Idempotency-Key per request.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { isPostedTransfer } from './transfer-contract.mjs';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const rawVus = __ENV.VUS || '50';
const VUS = Number(rawVus);
if (!/^[1-9][0-9]*$/.test(rawVus) || !Number.isSafeInteger(VUS)) {
  throw new Error('VUS must be a positive integer');
}

const pace = __ENV.PACE_SECONDS ?? '0';
const pause = Number(pace);
if (!/^[0-9]+(?:\.[0-9]+)?$/.test(pace) || !Number.isFinite(pause) || pause > 60) {
  throw new Error('PACE_SECONDS must be a number between 0 and 60');
}

export const options = {
  scenarios: {
    transfers: {
      executor: 'constant-vus',
      vus: VUS,
      duration: __ENV.DURATION || '60s',
    },
  },
  thresholds: {
    'http_req_failed{name:transfer}': ['rate<0.01'],
    'checks{phase:transfer}': ['rate>0.99'],
    transfers_ok: ['count>0'],
    'http_req_duration{name:transfer}': ['p(95)<200', 'p(99)<500'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

const transfers = new Counter('transfers_ok');

function token(subject, roles) {
  const r = http.post(`${BASE}/auth/token`, JSON.stringify({ subject, roles }),
    { headers: { 'Content-Type': 'application/json' } });
  expectStatus(r, 200, "mint development token");
  return requiredString(r, 'token', "mint development token");
}

function expectStatus(response, expected, step) {
  if (response.status !== expected) {
    throw new Error(`${step}: expected HTTP ${expected}, got ${response.status}`);
  }
}

function requiredString(response, field, step) {
  const value = response.json(field);
  if (typeof value !== 'string' || value.length === 0) {
    throw new Error(`${step}: missing ${field}`);
  }
  return value;
}

function headers(tok, key) {
  const h = { 'Content-Type': 'application/json', Authorization: `Bearer ${tok}` };
  if (key) h['Idempotency-Key'] = key;
  return { headers: h };
}

function uuid() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
  });
}

export function setup() {
  const runId = uuid();
  const admin = token(`k6-admin-${runId}`, ['ADMIN']);
  const users = [];
  for (let i = 0; i < VUS; i++) {
    const tok = token(`k6-user-${runId}-${i}`, ['USER']);
    const accts = [];
    for (let j = 0; j < 2; j++) {
      const r = http.post(`${BASE}/api/accounts`, JSON.stringify({ currency: 'USD' }), headers(tok));
      const step = `VU ${i + 1} account ${j + 1}`;
      expectStatus(r, 201, `create ${step}`);
      accts.push(requiredString(r, 'id', `create ${step}`));
      const deposit = http.post(`${BASE}/api/accounts/${accts[j]}/deposits`, JSON.stringify({ amount: 1000000000 }),
        headers(admin, uuid()));
      expectStatus(deposit, 201, `fund ${step}`);
      if (pause > 0) sleep(pause);
    }
    users.push({ tok, accts });
  }
  return { users };
}

export default function (data) {
  const u = data.users[(__VU - 1) % data.users.length];
  const dir = Math.random() < 0.5;
  const request = {
    fromAccountId: u.accts[dir ? 0 : 1],
    toAccountId: u.accts[dir ? 1 : 0],
    amount: 1 + Math.floor(Math.random() * 1000),
    currency: 'USD',
  };
  const r = http.post(`${BASE}/api/transfers`, JSON.stringify(request),
    Object.assign(headers(u.tok, uuid()), { tags: { name: 'transfer' } }));
  if (check(r, { 'transfer posted as requested': (res) => isPostedTransfer(res, request) },
    { phase: 'transfer' })) {
    transfers.add(1);
  }
  if (pause > 0) sleep(pause);
}
