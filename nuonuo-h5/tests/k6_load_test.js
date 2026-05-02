import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate } from 'k6/metrics';

export const errorRate = new Rate('errors');

export const options = {
  stages: [
    { duration: '10s', target: 10 },  // ramp up to 10 VUs
    { duration: '20s', target: 20 },  // sustained 20 VUs
    { duration: '10s', target: 0 },   // ramp down
  ],
  thresholds: {
    http_req_duration: ['p(95)<3000'],
    errors: ['rate<0.05'],
  },
};

const BASE_URL = __ENV.API_BASE_URL || 'http://127.0.0.1:8080';

export default function () {
  const unique = `${__VU}_${__ITER}_${Date.now()}`;
  const account = `136${String(Math.floor(10000000 + Math.random() * 89999999))}`;
  const password = 'K6LoadTest@2026';

  // 1. Register
  const regRes = http.post(
    `${BASE_URL}/api/v1/user/register`,
    JSON.stringify({ account, password, confirmPassword: password, nickname: `k6_${unique}` }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  const regOk = check(regRes, {
    'register status 200': (r) => r.status === 200,
  });
  errorRate.add(!regOk);

  let token = '';
  try {
    token = regRes.json('data.token') || '';
  } catch (_) {}

  if (!token) {
    sleep(1);
    return;
  }

  const authHeaders = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${token}`,
  };

  // 2. Ingredient check (deterministic guardrail)
  const ingRes = http.post(
    `${BASE_URL}/api/v1/ingredient/check`,
    JSON.stringify({ sessionId: `k6_sess_${unique}`, text: '果酸和水杨酸能一起刷吗' }),
    { headers: authHeaders }
  );
  const ingOk = check(ingRes, {
    'ingredient check 200': (r) => r.status === 200,
  });
  errorRate.add(!ingOk);

  // 3. Chat SSE stream
  const chatRes = http.post(
    `${BASE_URL}/api/v1/chat/stream`,
    JSON.stringify({ sessionId: `k6_sess_${unique}`, prompt: '干敏肌日常怎么保湿？' }),
    { headers: authHeaders, timeout: '15s' }
  );
  const chatOk = check(chatRes, {
    'chat stream 200': (r) => r.status === 200,
  });
  errorRate.add(!chatOk);

  sleep(1);
}
