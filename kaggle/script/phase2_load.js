import http from 'k6/http';

const workload = __ENV.WORKLOAD;
const rate = Number(__ENV.RATE);
const baseUrl = `http://127.0.0.1:${__ENV.PORT}`;

export const options = {
  discardResponseBodies: true,
  scenarios: {
    [workload]: {
      executor: 'constant-arrival-rate',
      rate,
      timeUnit: '1s',
      duration: `${__ENV.DURATION_SECONDS}s`,
      preAllocatedVUs: 50,
      maxVUs: 100,
      gracefulStop: '6s',
    },
  },
  systemTags: ['name', 'method', 'status', 'scenario', 'error_code'],
};

function get(path, name, headers = {}) {
  http.get(`${baseUrl}${path}`, { tags: { name }, headers, timeout: '5s' });
}

export default function () {
  if (workload === 'login') {
    http.post(`${baseUrl}/api/auth/token`, JSON.stringify({
      email: 'an.customer@byteme.example',
      password: 'ByteMeDemo!2026',
    }), {
      headers: { 'Content-Type': 'application/json' },
      tags: { name: 'POST /api/auth/token' },
      timeout: '5s',
    });
    return;
  }

  get('/api/foods?categoryId=1', 'GET /api/foods');
  get(`/api/foods/search?q=${encodeURIComponent('phở')}`, 'GET /api/foods/search');
  get('/api/orders?page=0&size=5', 'GET /api/orders', {
    Authorization: `Bearer ${__ENV.EMPLOYEE_TOKEN}`,
  });
}
