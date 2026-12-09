import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from trusted_runner import verify


class TrustedRunnerTest(unittest.TestCase):
    def test_fresh_results_and_deployment_drift(self):
        revision, trusted = 'a' * 40, 'b' * 40
        row = 'container image running started 0 traefik'
        manifest = dict(revision=revision, test_revision=trusted, target='dev_test_2',
                        project='test', containers=[row])

        def run(args, **kwargs):
            self.assertEqual(args[:4], ['/bin/sh', 'scripts/testing/test.sh', 'eval', 'test-users'])
            report_dir = Path(args[-1].split('=', 1)[1])
            self.assertFalse(list(report_dir.iterdir()))
            (report_dir / 'TEST-fixture.xml').write_text(
                '<testsuite><testcase/><testcase><skipped/></testcase></testsuite>')
            return type('Result', (), {'returncode': 0})()

        with tempfile.TemporaryDirectory() as directory:
            for after in ([row], ['replacement']):
                with patch('trusted_runner.command', side_effect=[trusted, '', '127.0.0.1:4443']), \
                     patch('trusted_runner.snapshot', side_effect=[[row], after]), \
                     patch('trusted_runner.subprocess.run', side_effect=run):
                    if after == [row]:
                        report = verify('test-users', 'dev_test_2', revision, Path(directory), manifest)
                        self.assertTrue(report['passed'])
                        self.assertEqual(report['executed'], 1)
                    else:
                        with self.assertRaisesRegex(ValueError, 'changed'):
                            verify('test-users', 'dev_test_2', revision, Path(directory), manifest)