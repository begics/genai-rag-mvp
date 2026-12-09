import unittest
from unittest.mock import Mock, patch

from live_review import Verdict, update_verdict


class LiveReviewTest(unittest.TestCase):
    def test_readiness_uses_current_evidence_and_reviewer(self):
        base, revision = 'a' * 40, 'b' * 40
        stub = dict(revision=revision, suite='frontend', target='stub', executed=1, passed=True)
        report = dict(branch='crew/example', revision=revision, base=base, verification=stub,
                      design=dict(brief=dict(criteria={'1': 'Upload works'}),
                                  design=dict(detail='Upload', impacts={'1': ['frontend']}),
                                  active=['frontend', 'e2e'], skipped={}))
        live = dict(revision=revision, suite='browser-live', target='dev_test_2',
                    executed=1, passed=True)
        reviewer = Mock(return_value=Verdict(findings={'1': 'Verified'}, blockers={}))
        for evidence, blockers, ready in [(live, {}, True), (dict(live, passed=False), {}, False),
                                          (dict(live, revision=base), {}, False),
                                          (dict(live, executed=0), {}, False),
                                          (live, {'maintainer': 'Missing coverage'}, False)]:
            reviewer.return_value = Verdict(findings={'1': 'Reviewed'}, blockers=blockers)
            with self.subTest(evidence=evidence, blockers=blockers), patch(
                    'live_review.git', side_effect=[revision.encode(),
                    f'{revision} {base}'.encode(), b'diff', revision.encode(), revision.encode()]):
                result = update_verdict('.', report, revision, 'browser-live',
                                        Mock(return_value=evidence), reviewer)
                self.assertIs(result['ready'], ready)
                self.assertEqual(result['live_verification'], evidence)
                self.assertEqual(reviewer.call_args.kwargs['verification']['stub'], stub)

        run = Mock()
        with patch('live_review.git', return_value=base.encode()):
            with self.assertRaisesRegex(ValueError, 'no longer points'):
                update_verdict('.', report, revision, 'browser-live', run, reviewer)
        run.assert_not_called()