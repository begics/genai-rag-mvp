import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

export const options = {
  stages: [
    { duration: '2m', target: 25 },   // ramp up
    { duration: '5m', target: 50 },   // sustain
    { duration: '2m', target: 0 },    // ramp down
  ],
  thresholds: {
    http_req_duration: ['p(95)<3000', 'p(99)<8000'],
    http_req_failed: ['rate<0.05'],
    checks: ['rate>0.99'],
    rag_query_duration: ['p(95)<4000'],
    rag_query_failure_rate: ['rate<0.10'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'https://rag.preprod.localhost';
const WORKSPACE_ID = __ENV.WORKSPACE_ID || '00000000-0000-0000-0000-000000000000';
const ADMIN_USER = __ENV.ADMIN_USER || 'admin';
const ADMIN_PASSWORD = __ENV.ADMIN_PASSWORD || 'admin';

const loginFailures = new Counter('login_failures');
const queryFailureRate = new Rate('rag_query_failure_rate');
const queryDuration = new Trend('rag_query_duration');

const questions = [
  'How does Reciprocal Rank Fusion work?',
  'Compare the two leave policies.',
  'What are the key architectural decisions?',
  'Explain the document ingestion pipeline.',
  'What is the grounding verification process?',
];

export function setup() {
  // Authenticate once per test run
  const res = http.post(`${BASE_URL}/api/auth/login`, JSON.stringify({
    username: ADMIN_USER,
    password: ADMIN_PASSWORD,
  }), { headers: { 'Content-Type': 'application/json' } });

  if (res.status === 200) {
    try {
      return { token: res.json('token') };
    } catch (_) {
      loginFailures.add(1);
      return { token: null };
    }
  }
  loginFailures.add(1);
  return { token: null };
}

export default function (data) {
  const token = data.token;
  const headers = {
    'Content-Type': 'application/json',
    'Authorization': token ? `Bearer ${token}` : '',
    'X-Workspace-ID': WORKSPACE_ID,
  };

  // Health check
  let res = http.get(`${BASE_URL}/actuator/health`);
  check(res, { 'health is 200': (r) => r.status === 200 });

  // RAG query with a rotating question
  const question = questions[__VU % questions.length];
  const queryStart = Date.now();
  res = http.post(`${BASE_URL}/api/indexing-jobs/query`, JSON.stringify({
    question: question,
    source: 'preprod_test',
  }), { headers });
  const queryEnd = Date.now();
  queryDuration.add(queryEnd - queryStart);

  const queryOk = check(res, {
    'query is 200': (r) => r.status === 200,
    'query has answer': (r) => r.status === 200 && r.body && r.body.length > 0,
  });
  queryFailureRate.add(!queryOk);

  // Agent query (less frequent than RAG query)
  if (__VU % 3 === 0) {
    const agentStart = Date.now();
    res = http.post(`${BASE_URL}/api/agent/query`, JSON.stringify({
      question: 'Compare the two leave policies.',
      source: 'preprod_test',
    }), { headers });
    const agentEnd = Date.now();
    queryDuration.add(agentEnd - agentStart);
    check(res, {
      'agent query is 200': (r) => r.status === 200,
      'agent has answer': (r) => r.status === 200 && r.body && r.body.length > 0,
    });
  }

  sleep(2);
}

export function teardown(data) {
  // No cleanup needed for preprod smoke
}