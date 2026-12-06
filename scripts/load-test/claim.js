import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';

const claimed = new Counter('claimed_units');

export const options = {
  scenarios: {
    claim: {
      executor: 'ramping-vus',
      startVUs: 10,
      stages: [
        { duration: '30s', target: 50 },
        { duration: '60s', target: 50 },
        { duration: '10s', target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<500', 'p(99)<1000'],
    claimed_units: ['count>1000'],
  },
};

const BASE = __ENV.BASE_URL || 'http://localhost:8084';

export default function () {
  const payload = JSON.stringify({
    platform: 'doubao',
    workerId: `k6-${__VU}`,
  });

  const res = http.post(`${BASE}/internal/rpa/worker/assign`, payload, {
    headers: { 'Content-Type': 'application/json' },
  });

  const ok = check(res, {
    'status is 200': (r) => r.status === 200,
    'response has code': (r) => r.body && r.body.includes('"code"'),
  });

  if (ok) {
    try {
      const body = JSON.parse(res.body);
      if (body.data && body.data.id) {
        claimed.add(1);
      }
    } catch (e) {
      // 忽略非 JSON 响应，http_req_failed 会记录
    }
  }

  sleep(0.1);
}
