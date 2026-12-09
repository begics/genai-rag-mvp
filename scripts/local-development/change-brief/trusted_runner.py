#!/usr/bin/env python3
"""Run a fixed live suite from an operator-trusted checkout, not the candidate."""

import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET


def command(repo, *args, timeout=20):
    return subprocess.check_output(args, cwd=repo, text=True, stderr=subprocess.DEVNULL,
                                   timeout=timeout).strip()


def snapshot(repo, project):
    ids = command(repo, 'docker', 'ps', '-aq', '--no-trunc', '--filter',
                  f'label=com.docker.compose.project={project}').splitlines()
    if not ids or any(not re.fullmatch('[0-9a-f]{64}', item) for item in ids):
        raise ValueError('No valid deployment containers.')
    fields = ('{{.Id}} {{.Image}} {{.State.Status}} {{.State.StartedAt}} '
              '{{.RestartCount}} {{index .Config.Labels "com.docker.compose.service"}}')
    rows = command(repo, 'docker', 'inspect', '--format', fields, *ids).splitlines()
    if len(rows) != len(ids) or any(len(row.split()) != 6 or row.split()[2] != 'running'
                                   for row in rows):
        raise ValueError('Deployment is not fully running.')
    return sorted(rows)


def counts(directory):
    executed = failures = 0
    for path in directory.glob('TEST-*.xml'):
        root = ET.parse(path).getroot()
        if root.tag != 'testsuite':
            raise ValueError('Invalid Surefire report.')
        for case in root.findall('testcase'):
            if case.find('skipped') is None:
                executed += 1
                failures += int(case.find('error') is not None or case.find('failure') is not None)
    return executed, failures


def verify(suite, target, revision, repo, manifest):
    if (suite not in {'test-users', 'browser-live'} or target != 'dev_test_2'
            or not re.fullmatch('[0-9a-f]{40}|[0-9a-f]{64}', revision)
            or (suite == 'browser-live' and os.environ.get('RAG_CONFIRM_PAID_EVALUATION') != 'YES')):
        raise ValueError('Invalid live request or missing paid approval.')
    if (manifest['revision'] != revision or manifest['target'] != target
            or not re.fullmatch('[a-z0-9][a-z0-9_-]*', manifest['project'])):
        raise ValueError('Deployment manifest does not match the request.')
    trusted = manifest['test_revision']
    if (trusted == revision or command(repo, 'git', 'rev-parse', 'HEAD') != trusted
            or command(repo, 'git', 'status', '--porcelain', '--untracked-files=all')):
        raise ValueError('Use a clean, separately pinned trusted test checkout.')
    before = snapshot(repo, manifest['project'])
    if before != sorted(manifest['containers']):
        raise ValueError('Running containers do not match the operator deployment record.')
    proxies = [row.split()[0] for row in before if row.split()[-1] == 'traefik']
    if len(proxies) != 1:
        raise ValueError('Expected exactly one deployment proxy.')
    binding = command(repo, 'docker', 'port', proxies[0], '443/tcp')
    if not re.fullmatch(r'127\.0\.0\.1:[0-9]{1,5}', binding):
        raise ValueError('Expected a loopback HTTPS binding.')
    build = repo / 'target'
    build.mkdir(exist_ok=True)
    with TemporaryDirectory(prefix='crew-live-', dir=build) as temp:
        reports = Path(temp)
        url = 'https://app.localhost:' + binding.split(':')[1]
        env = dict(os.environ, RAG_EVAL_ENV_FILE='.env.dev_test_2',
                   RAG_EVAL_BASE_URL=url, RAG_USAGE_REPORT_DIR=temp)
        process = subprocess.run(['/bin/sh', 'scripts/testing/test.sh', 'eval', suite,
                                  f'-Drag.evaluation.base-url={url}',
                                  f'-Dsurefire.reportsDirectory={reports}'], cwd=repo, env=env,
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=540)
        executed, failures = counts(reports)
    if snapshot(repo, manifest['project']) != before:
        raise ValueError('Deployment changed during verification.')
    return dict(suite=suite, target=target, revision_before=revision, revision_after=revision,
                executed=executed, passed=process.returncode == failures == 0 and executed > 0)


def main():
    try:
        suite, target, revision = sys.argv[1:]
        repo = Path(os.environ['CREW_TRUSTED_TEST_REPO']).resolve(strict=True)
        manifest = json.loads(Path(os.environ['CREW_DEPLOYMENT_MANIFEST']).read_text())
        print(json.dumps(verify(suite, target, revision, repo, manifest)))
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError, ET.ParseError):
        print('Trusted verification failed: check approval, checkout, deployment record and runner prerequisites.',
              file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())