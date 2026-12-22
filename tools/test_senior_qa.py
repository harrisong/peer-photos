import importlib
import io
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

with patch.dict(os.environ, GITHUB_REPOSITORY='example/peer-photos', RUNNER_TEMP='.'):
    qa = importlib.import_module('senior-qa')


class SeniorQaTests(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.addCleanup(os.chdir, Path.cwd())
        os.chdir(workspace.name)
        self.source = Path('relay/src/server.js')
        self.source.parent.mkdir(parents=True)
        self.source.write_text('export const welcome = "goodbye";\n')
        self.test_path = Path('relay/test/welcome.test.js')
        self.test_path.parent.mkdir(parents=True)
        self.test = {'path': str(self.test_path), 'content': (
            "import test from 'node:test';\nimport assert from 'node:assert/strict';\n"
            "import { welcome } from '../src/server.js';\n"
            "test('greets a new peer', () => assert.equal(welcome, 'hello'));\n")}
        self.finding = {'title': 'Greet a new peer', 'behavior': 'Connecting should greet the peer.',
                        'before': '"goodbye"', 'after': '"hello"', 'test': self.test}

    def test_review_and_publish_include_the_test_in_the_same_commit(self):
        response = {'choices': [{'message': {'content': json.dumps({'findings': [
            {k: v for k, v in self.finding.items() if k != 'test'}, self.finding]})}}]}
        qa.run('git', 'init', '-q', '-b', 'main')
        qa.run('git', 'config', 'user.email', 'qa@example.test')
        qa.run('git', 'config', 'user.name', 'QA test')
        qa.run('git', 'add', str(self.source))
        qa.run('git', 'commit', '-qm', 'fixture')
        base = qa.run('git', 'rev-parse', 'HEAD')
        qa.run('git', 'init', '--bare', '-q', 'origin.git')
        qa.run('git', 'remote', 'add', 'origin', 'origin.git')
        with patch.dict(os.environ, GROQ_API_KEY='fixture', GITHUB_RUN_NUMBER='1'), \
             patch.object(qa.urllib.request, 'urlopen', return_value=io.BytesIO(json.dumps(response).encode())):
            qa.review()
        self.assertEqual(json.loads(qa.OUTPUT.read_text())['findings'], [self.finding])

        # Exercise real Git staging, commit and push; only the hosting API is stubbed.
        run = qa.run
        def hosted_run(*args):
            if args[:3] == ('gh', 'pr', 'create'):
                self.assertIn('--draft', args)
                body = args[args.index('--body') + 1]
                self.assertIn(str(self.test_path), body)
                self.assertIn(f'git restore --source={base} -- {self.source}', body)
                self.assertIn(f'git restore -- {self.source}', body)
                return 'fixture PR'
            return run(*args)
        with patch.object(qa, 'api', return_value=[]), patch.object(qa, 'run', side_effect=hosted_run):
            qa.publish_finding(self.source, self.finding, base)
        self.assertEqual(set(qa.run('git', 'diff', '--name-only', base, 'HEAD').splitlines()),
                         {str(self.source), str(self.test_path)})
        self.assertEqual(self.test_path.read_text(), self.test['content'])
        self.assertNotIn('goodbye', self.source.read_text())

    def test_rejects_missing_disabled_or_misplaced_tests(self):
        for test in (None, {}, dict(self.test, content=''), dict(self.test, content="test('empty', () => {});"),
                     dict(self.test, content="// test('example', () => assert.equal(1, 1));"),
                     dict(self.test, content=self.test['content'].replace('test(', 'test.skip(')),
                     dict(self.test, path='web/tests/unit/welcome.test.ts'),
                     dict(self.test, path='relay/test/../src/welcome.test.js')):
            with self.subTest(test=test):
                self.assertFalse(qa.valid_new_test(self.source, test))
        self.test_path.touch()
        self.assertFalse(qa.valid_new_test(self.source, self.test))

    def test_only_source_and_its_new_test_are_eligible_for_auto_merge(self):
        fix = {'status': 'modified', 'filename': str(self.source)}
        test = {'status': 'added', 'filename': str(self.test_path)}
        self.assertEqual(qa.source_with_test([test, fix]), str(self.source))
        for files in ([fix], [fix, dict(test, status='modified')],
                      [fix, dict(test, filename='relay/test/helper.js')],
                      [fix, dict(test, filename='web/tests/unit/welcome.test.ts')],
                      [fix, test, dict(fix, filename='.github/workflows/native.yml')]):
            with self.subTest(files=files):
                self.assertIsNone(qa.source_with_test(files))

    def test_green_builds_alone_do_not_authorize_merge(self):
        sha, base = 'a' * 40, 'b' * 40
        branch = qa.PREFIX + 'example'
        pr = {'number': 3, 'draft': False, 'head': {'ref': branch, 'sha': sha, 'repo': {'full_name': qa.REPO}},
              'base': {'ref': 'main'}, 'user': {'login': 'bot'}, 'body': f'<!-- senior-qa-head: {sha} -->'}
        green = {'head_branch': branch, 'conclusion': 'success', 'id': 4,
                 'pull_requests': [{'number': 3, 'base': {'sha': base}}]}
        responses = {'pulls/3/files': [{'filename': 'ios/PeerPhotos/Library.swift', 'status': 'modified'},
                                       {'filename': 'ios/PeerPhotosTests/LibraryTests.swift', 'status': 'added'}],
                     'git/ref/heads/main': {'object': {'sha': base}}, f'compare/{base}...{sha}': {'behind_by': 0},
                     f'actions/workflows/native.yml/runs?event=pull_request&head_sha={sha}': {'workflow_runs': [green]},
                     'actions/runs/4/jobs': {'jobs': [{'name': j, 'conclusion': 'success'} for j in
                                                      ('android', 'ios', 'relay', 'Android WebRTC integration')]}}
        for decision in ('', 'CHANGES_REQUESTED', 'REVIEW_REQUIRED', 'APPROVED'):
            state = json.dumps({'mergeStateStatus': 'CLEAN', 'reviewDecision': decision})
            with self.subTest(decision=decision), patch.object(qa, 'api', side_effect=responses.__getitem__), \
                 patch.object(qa, 'run', return_value=state) as run:
                qa.reconcile(pr, 'bot')
                merged = any(call.args[:3] == ('gh', 'pr', 'merge') for call in run.call_args_list)
                self.assertEqual(merged, decision == 'APPROVED')

    def test_known_runner_formats_are_accepted_for_each_reviewed_component(self):
        root = Path(qa.__file__).resolve().parents[1]
        examples = {
            'android/app/src/main/java/app/peerphotos/AppUpdater.kt': 'android/app/src/test/java/app/peerphotos/UpdateProgressTest.kt',
            'android/app/src/main/java/app/peerphotos/PhonePhotos.kt': 'android/app/src/androidTest/java/app/peerphotos/PhonePhotosTest.kt',
            'ios/PeerPhotos/Library.swift': 'ios/PeerPhotosTests/PeopleIndexTests.swift',
            'core/src/main/kotlin/app/peerphotos/core/Updates.kt': 'core/src/test/kotlin/app/peerphotos/core/UpdatesTest.kt',
            'web/src/storage/capture-date.ts': 'web/tests/unit/capture-date.test.ts',
            'network/src/transport.ts': 'web/tests/e2e/trystero.spec.ts',
        }
        for source, path in examples.items():
            with self.subTest(source=source):
                self.assertTrue(qa.valid_new_test(Path(source), {'path': path, 'content': (root / path).read_text()}))
