"""Bootstrap and shell regression checks; Docker is stubbed for portability cases."""
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

DOCKER_DIR = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('bootstrap', DOCKER_DIR / 'stack-bootstrap.py')
bootstrap = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bootstrap)


class BootstrapTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.state = Path(self.tmp.name)
        self.env = patch.dict(os.environ, {}, clear=True)
        self.env.start()
        self.addCleanup(self.env.stop)

    def test_standard_ca_and_jwt_without_host_configuration(self):
        bootstrap.prepare(self.state)
        self.assertIn('BEGIN CERTIFICATE', (self.state / 'ca-bundle.pem').read_text())

        secret = (self.state / 'runtime.env').read_text()
        self.assertTrue(secret.startswith('JWT_SECRET='))
        self.assertGreater(len(secret), 70)
        if os.name != 'nt':
            self.assertEqual((self.state / 'runtime.env').stat().st_mode & 0o777, 0o600)
        self.assertEqual(json.loads((self.state / 'proxy.compose.yml').read_text()), {'services': {}})
        bootstrap.prepare(self.state)
        self.assertEqual((self.state / 'runtime.env').read_text(), secret)

    def test_perplexity_credentials_and_selector_follow_source_env_without_stale_values(self):
        (self.state / 'source.env').write_text('PERPLEXITY_API_KEY="test-only-pplx"\nPERPLEXITY_AGENT_PRESET=sonar-pro\n')
        bootstrap.prepare(self.state)
        runtime = (self.state / 'runtime.env').read_text()
        self.assertIn('PERPLEXITY_API_KEY=test-only-pplx\n', runtime)
        self.assertIn('PERPLEXITY_AGENT_PRESET=sonar-pro\n', runtime)
        (self.state / 'source.env').write_text('PERPLEXITY_AGENT_MODEL=provider/model\n')
        bootstrap.prepare(self.state)
        runtime = (self.state / 'runtime.env').read_text()
        self.assertNotIn('PERPLEXITY_API_KEY=', runtime)
        self.assertNotIn('PERPLEXITY_AGENT_PRESET=', runtime)
        self.assertIn('PERPLEXITY_AGENT_MODEL=provider/model\n', runtime)

    def test_custom_ca_is_preserved(self):
        os.environ['STACK_CUSTOM_CA'] = '1'
        (self.state / 'ca-bundle.pem').write_text('custom CA')
        bootstrap.prepare(self.state)
        self.assertEqual((self.state / 'ca-bundle.pem').read_text(), 'custom CA')

    def test_contextual_evidence_count_is_forwarded_and_removed_without_stale_setting(self):
        (self.state / 'source.env').write_text('CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE="3"\n')
        bootstrap.prepare(self.state)
        self.assertIn('CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE=3\n', (self.state / 'runtime.env').read_text())
        (self.state / 'source.env').write_text('')
        bootstrap.prepare(self.state)
        self.assertNotIn('CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE=', (self.state / 'runtime.env').read_text())
        (self.state / 'source.env').write_text('CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE=4\n')
        with self.assertRaises(ValueError):
            bootstrap.prepare(self.state)

    def test_rerank_input_can_be_rolled_back_and_reset(self):
        for value, expected in (('nearest-chunk', True), ('', False)):
            (self.state / 'source.env').write_text(f'CONTEXTUAL_RERANK_INPUT={value}\n')
            bootstrap.prepare(self.state)
            self.assertEqual('CONTEXTUAL_RERANK_INPUT=nearest-chunk\n' in (self.state / 'runtime.env').read_text(), expected)
        (self.state / 'source.env').write_text('CONTEXTUAL_RERANK_INPUT=unknown\n')
        with self.assertRaises(ValueError):
            bootstrap.prepare(self.state)

    def test_contextual_relation_mode_is_forwarded_removed_and_validated(self) -> None:
        (self.state / 'source.env').write_text('CONTEXTUAL_RELATION_RETRIEVAL="chunk-and-relation-v1"\n')
        bootstrap.prepare(self.state)
        self.assertIn('CONTEXTUAL_RELATION_RETRIEVAL=chunk-and-relation-v1\n', (self.state / 'runtime.env').read_text())
        (self.state / 'source.env').write_text('')
        bootstrap.prepare(self.state)
        self.assertNotIn('CONTEXTUAL_RELATION_RETRIEVAL=', (self.state / 'runtime.env').read_text())
        (self.state / 'source.env').write_text('CONTEXTUAL_RELATION_RETRIEVAL=unbounded\n')
        with self.assertRaises(ValueError):
            bootstrap.prepare(self.state)

    def test_langsmith_credentials_are_copied_without_printing_into_runtime_env(self):
        os.environ['STACK_CUSTOM_CA'] = '1'
        (self.state / 'ca-bundle.pem').write_text('test certificate', encoding='utf-8')
        bootstrap.prepare(self.state)
        (self.state / 'source.env').write_text(
            'LANGCHAIN_API_KEY=private-test-key\nLANGCHAIN_PROJECT=unrelated-evaluation-project\n',
            encoding='utf-8',
        )

        bootstrap.prepare(self.state)

        runtime = (self.state / 'runtime.env').read_text(encoding='utf-8')
        self.assertIn('LANGSMITH_API_KEY=private-test-key\n', runtime)
        self.assertNotIn('LANGCHAIN_API_KEY=', runtime)
        self.assertNotIn('LANGSMITH_PROJECT=unrelated-evaluation-project', runtime)
        if os.name != 'nt':
            self.assertEqual((self.state / 'runtime.env').stat().st_mode & 0o777, 0o600)

    def test_proxy_mapping_is_optional_and_host_network_only_when_requested(self):
        os.environ['HTTPS_PROXY'] = 'http://proxy.test:8080'
        with patch.object(bootstrap.socket, 'gethostbyname', return_value='192.0.2.1'):
            bootstrap.prepare(self.state)
            settings = json.loads((self.state / 'proxy.compose.yml').read_text())['services']
            self.assertEqual(settings['embedding']['extra_hosts'], {'proxy.test': '192.0.2.1'})
            self.assertNotIn('network', settings['server']['build'])
            os.environ['STACK_BUILD_NETWORK'] = 'host'
            bootstrap.prepare(self.state)
            settings = json.loads((self.state / 'proxy.compose.yml').read_text())['services']
            self.assertEqual(settings['server']['build']['network'], 'host')
        self.assertIn('systemProp.https.proxyPort=8080', (self.state / 'gradle.properties').read_text())


class ShellTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix='travelmate scripts ')
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.repo = self.root / 'repo with spaces'
        self.scripts = self.repo / 'Docker'
        self.scripts.mkdir(parents=True)
        for source in DOCKER_DIR.glob('*.sh'):
            shutil.copyfile(source, self.scripts / source.name)
        (self.scripts / 'init').mkdir()
        (self.scripts / 'init/01-schema.sql').write_text('-- test schema\n')
        shutil.copytree(DOCKER_DIR / 'migrations', self.scripts / 'migrations')
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        self.log = self.root / 'calls.jsonl'
        self.env = dict(os.environ)
        for name in ['SSL_CERT_FILE', 'HTTP_PROXY', 'HTTPS_PROXY', 'STACK_STATE_DIR',
                     'BUILDX_CONFIG', 'STACK_WAIT_TIMEOUT', 'MSYS_NO_PATHCONV', 'MSYS2_ARG_CONV_EXCL']:
            self.env.pop(name, None)
        self.env.update(PATH=str(self.bin) + os.pathsep + os.environ['PATH'],
                        FAKE_LOG=str(self.log))
        self.executable('docker', f'''#!{sys.executable}
import json, os, pathlib, sys
args = sys.argv[1:]
with open(os.environ['FAKE_LOG'], 'a') as log:
    log.write(json.dumps({{'args': args, 'pathconv': os.environ.get('MSYS_NO_PATHCONV')}}) + '\\n')
if args[0] == 'run':
    mount = next(x for x in args if x.startswith('type=bind,source=') and x.endswith('target=/stack'))
    source = mount.split('source=', 1)[1].rsplit(',target=', 1)[0]
    if source.startswith('C:'):
        source = source[2:]
    state = pathlib.Path(source)
    (state / 'runtime.env').write_text('JWT_SECRET=test-only\\n')
    (state / 'proxy.compose.yml').write_text('{{"services":{{}}}}')
if args[0] == 'inspect':
    if os.environ.get('FAKE_STATE') == 'missing':
        sys.exit(1)
    print(os.environ.get('FAKE_STATE', 'healthy'))
''')
        for command in ('python', 'python3'):
            self.executable(command, '#!/bin/bash\necho "Host Python must not be called" >&2\nexit 93\n')

    def executable(self, name, text):
        file = self.bin / name
        file.write_text(text)
        file.chmod(0o755)

    def run_script(self, name, *args):
        return subprocess.run(['/bin/bash', str(self.scripts / name), *args], env=self.env,
                              text=True, capture_output=True, timeout=10)

    def calls(self):
        return [json.loads(line) for line in self.log.read_text().splitlines()]

    def test_start_without_host_python_or_linux_ca_path(self):
        result = self.run_script('stack-up.sh')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(
            (self.scripts / 'build/stack/init/02-planning-context.sql').read_text(),
            (DOCKER_DIR / 'migrations/20261013_add_planning_context.sql').read_text(),
        )
        self.assertEqual(
            (self.scripts / 'build/stack/init/03-place-recommendation-messaging.sql').read_text(),
            (DOCKER_DIR / 'migrations/20261025_place_recommendation_messaging.sql').read_text(),
        )
        self.assertEqual(
            (self.scripts / 'build/stack/init/04-plan-character-emotion.sql').read_text(),
            (DOCKER_DIR / 'migrations/20261104_add_plan_character_emotion.sql').read_text(),
        )
        self.assertEqual(
            (self.scripts / 'build/stack/init/05-lili-dialogue-and-recommendation-jobs.sql').read_text(),
            (DOCKER_DIR / 'migrations/20261105_lili_dialogue_and_recommendation_jobs.sql').read_text(),
        )
        self.assertEqual(
            (self.scripts / 'build/stack/init/06-planning-job-failure-dialogue.sql').read_text(),
            (DOCKER_DIR / 'migrations/20261105c_planning_job_failure_dialogue.sql').read_text(),
        )
        self.assertEqual(
            (self.scripts / 'build/stack/init/07-place-districts-and-status.sql').read_text(),
            (DOCKER_DIR / 'migrations/20261226_place_districts_and_status.sql').read_text(),
        )
        calls = self.calls()
        helper = next(x['args'] for x in calls if x['args'][0] == 'run')
        self.assertIn('/bootstrap.py', helper)
        self.assertTrue(any('repo with spaces' in x and 'target=/stack' in x for x in helper))
        self.assertTrue(any(x['args'][-2:] == ['up', '-d'] for x in calls))

    def test_git_bash_native_paths_and_msys_conversion_disabled(self):
        self.executable('cygpath', '#!/bin/bash\nprintf "C:%s\\n" "$2"\n')
        self.executable('uname', '#!/bin/bash\necho MINGW64_NT-10.0\n')
        result = self.run_script('stack-up.sh')
        self.assertEqual(result.returncode, 0, result.stderr)
        calls = self.calls()
        helper = next(x for x in calls if x['args'][0] == 'run')
        self.assertEqual(helper['pathconv'], '1')
        self.assertTrue(any(x.startswith('type=bind,source=C:/') for x in helper['args']))
        compose = next(x['args'] for x in calls if '--env-file' in x['args'])
        self.assertTrue(compose[compose.index('--env-file') + 1].startswith('C:/'))

    def test_invalid_explicit_ca_stops_before_compose_up(self):
        self.env['SSL_CERT_FILE'] = '/does-not-exist.pem'
        result = self.run_script('stack-up.sh')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Fix or unset it', result.stderr)
        self.assertFalse(any('up' in x['args'] for x in self.calls()))

    def test_wait_needs_no_python_and_succeeds_when_all_healthy(self):
        result = self.run_script('stack-wait.sh')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('passed Docker healthchecks', result.stdout)
        inspected_names = {call['args'][-1] for call in self.calls() if call['args'][0] == 'inspect'}
        self.assertTrue({'travelmate-search-postgres', 'travelmate-kafka', 'travelmate-kafka-ui'} <= inspected_names)

    def test_wait_rejects_missing_and_unhealthy_services(self):
        for state in ['missing', 'unhealthy', 'starting', 'exited']:
            with self.subTest(state=state):
                self.env.update(FAKE_STATE=state, STACK_WAIT_TIMEOUT='0')
                result = self.run_script('stack-wait.sh')
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn('passed Docker healthchecks', result.stdout)

    def test_invalid_timeout_and_uninitialized_status_fail_clearly(self):
        self.env['STACK_WAIT_TIMEOUT'] = 'invalid'
        result = self.run_script('stack-wait.sh')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('non-negative integer', result.stderr)
        result = self.run_script('stack-status.sh')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('stack-up.sh', result.stderr)


if __name__ == '__main__':
    unittest.main()
