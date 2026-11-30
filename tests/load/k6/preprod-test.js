import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  stages: [
    { duration: '2m', target: 50 },   // ramp up
    { duration: '5m', target: 50 },   // sustain
    { duration: '2m', target: 0 },    // ramp down
  ],
  thresholds: {
    http_req_duration: ['p(95)<3000'],
    http_req_failed: ['rate<0.05'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'https://rag.preprod.localhost';

export default function () {
  // Run a RAG query against the pre-production environment.
  let res = http.post(`${BASE_URL}/api/rag/query`, JSON.stringify({
    question: 'How does Reciprocal Rank Fusion work?',
    source: 'preprod_test'
  }), { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'query is 200': (r) => r.status === 200 });

  // Agent query
  res = http.post(`${BASE_URL}/api/agent/query`, JSON.stringify({
    question: 'Compare the two leave policies.',
    source: 'preprod_test'
  }), { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'agent query is 200': (r) => r.status === 200 });

  sleep(2);
}