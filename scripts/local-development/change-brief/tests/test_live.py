import json
import unittest
from unittest.mock import patch

from live import live_runner


class LiveTest(unittest.TestCase):
    def test_paid_suite_requires_separate_approval(self):
        with self.assertRaises(ValueError):
            live_runner('/operator/check', 'browser-live', 'a' * 40)

    @patch('live.subprocess.run')
    def test_revision_and_one_use_grant(self, process):
        revision = 'a' * 40
        run = live_runner('/operator/check', 'test-users', revision)
        self.assertFalse(run('b' * 40)['passed'])
        process.assert_not_called()
        process.return_value.stdout = json.dumps(dict(suite='test-users', target='dev_test_2',
            revision_before=revision, revision_after=revision, executed=1, passed=True))
        self.assertTrue(run(revision)['passed'])
        self.assertFalse(run(revision)['passed'])
        process.assert_called_once()

    @patch('live.subprocess.run')
    def test_rejects_deployment_change_and_empty_results(self, process):
        revision = 'a' * 40
        for after, executed in [('b' * 40, 1), (revision, 0)]:
            process.return_value.stdout = json.dumps(dict(suite='test-users', target='dev_test_2',
                revision_before=revision, revision_after=after, executed=executed, passed=True))
            self.assertFalse(live_runner('/operator/check', 'test-users', revision)(revision)['passed'])