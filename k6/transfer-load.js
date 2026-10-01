// Transfer throughput and latency under a constant arrival rate.
// Run against docker compose (see docs/load-test.md for the exact command).
import http from 'k6/http';
import { check, fail } from 'k6';

const API = __ENV.API || 'http://ledger:8080';
const IDP = __ENV.IDP || 'http://mock-oauth2:8080/default/token';
// Tokens must carry the issuer clients see (localhost), whatever network k6 runs in.
const IDP_HOST = __ENV.IDP_HOST || 'localhost:18090';
const RATE = Number(__ENV.RATE || 100);
const DURATION = __ENV.DURATION || '60s';
const ACCOUNTS_PER_OWNER = Number(__ENV.ACCOUNTS_PER_OWNER || 25);

// Every account is funded far beyond what the test can spend, so anything but 201 is a failure.
http.setResponseCallback(http.expectedStatuses(200, 201));

export const options = {
  scenarios: {
    transfers: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 100,
      maxVUs: 400,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    'http_req_duration{name:transfer}': ['p(95)<250', 'p(99)<500'],
    checks: ['rate>0.99'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

function token(clientId) {
  const res = http.post(
    IDP,
    { grant_type: 'client_credentials', client_id: clientId, client_secret: 'k6' },
    { headers: { Host: IDP_HOST } },
  );
  if (res.status !== 200) fail(`token for ${clientId}: ${res.status} ${res.body}`);
  return res.json('access_token');
}

let sequence = 0;
function key() {
  sequence += 1;
  // __ITER does not exist in setup(); VU id + counter + randomness is unique enough.
  return `k6-${__VU}-${sequence}-${Math.random().toString(36).slice(2)}-${Date.now()}`;
}

function post(bearer, path, body, name) {
  return http.post(`${API}${path}`, JSON.stringify(body), {
    headers: {
      Authorization: `Bearer ${bearer}`,
      'Content-Type': 'application/json',
      'Idempotency-Key': key(),
    },
    tags: { name },
  });
}

export function setup() {
  const tokens = { alice: token('alice'), bob: token('bob'), operator: token('operator') };
  const accounts = [];
  for (const owner of ['alice', 'bob']) {
    for (let i = 0; i < ACCOUNTS_PER_OWNER; i++) {
      const opened = post(tokens[owner], '/v1/accounts', { currency: 'BRL' }, 'open');
      if (opened.status !== 201) fail(`open account: ${opened.status} ${opened.body}`);
      const id = opened.json('id');
      const funded = post(
        tokens.operator,
        '/v1/deposits',
        { accountId: id, amount: 100000000, currency: 'BRL', description: 'k6 funding' },
        'deposit',
      );
      if (funded.status !== 201) fail(`fund account: ${funded.status} ${funded.body}`);
      accounts.push({ id, owner });
    }
  }
  return { tokens, accounts };
}

export default function (data) {
  const { accounts, tokens } = data;
  const from = accounts[Math.floor(Math.random() * accounts.length)];
  let to = from;
  while (to.id === from.id) {
    to = accounts[Math.floor(Math.random() * accounts.length)];
  }
  const res = post(
    tokens[from.owner],
    '/v1/transfers',
    {
      sourceAccountId: from.id,
      destinationAccountId: to.id,
      amount: 1 + Math.floor(Math.random() * 1000),
      currency: 'BRL',
    },
    'transfer',
  );
  check(res, { 'transfer accepted (201)': (r) => r.status === 201 });
}
