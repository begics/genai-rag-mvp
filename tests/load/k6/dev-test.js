import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  vus: 5,
  duration: '30s',
  thresholds: {
    http_req_duration: ['p(95)<2000'],
    http_req_failed: ['rate<0.05'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'https://rag.localhost';

export default function () {
  // Check service health.
  let res = http.get(`${BASE_URL}/actuator/health`);
  check(res, { 'health is 200': (r) => r.status === 200 });

  // RAG query
  res = http.post(`${BASE_URL}/api/rag/query`, JSON.stringify({
    question: 'What is RAG?',
    source: 'dev_test'
  }), { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'query is 200': (r) => r.status === 200 });

  sleep(1);
}