import http from 'k6/http';
import { check } from 'k6';
import { Rate } from 'k6/metrics';

const RATE = Number(__ENV.RATE || 50);
const DURATION = __ENV.DURATION || '60s';
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const API_KEY = __ENV.API_KEY || 'key-a';
const SUCCESS_THRESHOLD = Number(__ENV.SUCCESS_THRESHOLD || 0.95);
const P95_MS = Number(__ENV.P95_MS || 500);

const paymentSuccess = new Rate('payment_success');
const paymentFailed = new Rate('payment_failed');

export const options = {
  scenarios: {
    steady: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: Math.max(20, Math.ceil(RATE / 2)),
      maxVUs: Math.max(100, RATE * 4),
      gracefulStop: '10s',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: [`p(95)<${P95_MS}`],
    payment_success: [`rate>${SUCCESS_THRESHOLD}`],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

function randomId(length) {
  const alphabet = 'abcdefghijklmnopqrstuvwxyz0123456789';
  let value = '';
  for (let i = 0; i < length; i++) {
    value += alphabet.charAt(Math.floor(Math.random() * alphabet.length));
  }
  return value;
}

export default function () {
  const payload = JSON.stringify({
    merchant_id: 'merchant-a',
    amount_minor: 1999,
    currency: 'INR',
    method_token: 'tok_' + randomId(12),
  });

  const idempotencyKey = `${__VU}-${__ITER}-${Date.now()}-${randomId(6)}`;

  const response = http.post(`${BASE_URL}/payments`, payload, {
    headers: {
      'Content-Type': 'application/json',
      Authorization: API_KEY,
      'Idempotency-Key': idempotencyKey,
    },
  });

  let body = {};
  try {
    body = response.json() || {};
  } catch (e) {
    body = {};
  }

  const accepted = response.status === 200 || response.status === 201;
  const captured = accepted && body.status === 'CAPTURED';
  const failed = accepted && body.status === 'FAILED';

  paymentSuccess.add(captured);
  paymentFailed.add(failed);

  check(response, {
    'http accepted': () => accepted,
    'payment captured': () => captured,
  });
}

function metricValue(metrics, name, key) {
  const metric = metrics[name];
  if (!metric || !metric.values || typeof metric.values[key] !== 'number') {
    return 0;
  }
  return metric.values[key];
}

function fixed(value, digits) {
  return Number(value).toFixed(digits);
}

export function handleSummary(data) {
  const metrics = data.metrics || {};
  const throughput = metricValue(metrics, 'http_reqs', 'rate');
  const p95 = metricValue(metrics, 'http_req_duration', 'p(95)');
  const success = metricValue(metrics, 'payment_success', 'rate');
  const httpFailure = metricValue(metrics, 'http_req_failed', 'rate');
  const paymentFailure = metricValue(metrics, 'payment_failed', 'rate');
  const requests = metricValue(metrics, 'http_reqs', 'count');
  const checks = metricValue(metrics, 'checks', 'rate');

  const lines = [
    '',
    '=== payment orchestrator load summary ===',
    `throughput:       ${fixed(throughput, 1)} req/s`,
    `p95 latency:      ${fixed(p95, 1)} ms`,
    `payment success:  ${fixed(success * 100, 2)}%`,
    `http failure:     ${fixed(httpFailure * 100, 2)}%`,
    `payment failed:   ${fixed(paymentFailure * 100, 2)}%`,
    `check success:    ${fixed(checks * 100, 2)}%`,
    `requests:         ${requests}`,
    '',
  ];

  const output = { stdout: lines.join('\n') };
  if (__ENV.SUMMARY_PATH) {
    output[__ENV.SUMMARY_PATH] = JSON.stringify(data, null, 2);
  }
  return output;
}
