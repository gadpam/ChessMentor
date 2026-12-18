"""Guard the CI critical path and the same-run device dependency handoff."""
from pathlib import Path
import unittest


class ParallelDevicePipelineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflow = (Path(__file__).resolve().parents[1] / 'workflows/android-ci.yml').read_text()

    def job(self, name, next_name):
        return self.workflow.split(f'  {name}:\n', 1)[1].split(f'  {next_name}:\n', 1)[0]

    def test_preparation_runs_independently_of_jvm_and_produces_bundle(self):
        unit = self.job('test-and-lint', 'prepare-device-tests')
        prepare = self.job('prepare-device-tests', 'build-apks')
        self.assertIn('Run JVM unit tests', unit)
        self.assertIn('Run Android Lint', unit)
        self.assertNotIn(':app:assembleDebugAndroidTest', unit)
        self.assertIn('needs: page-size-16kb-scope', prepare)
        self.assertNotIn('needs: test-and-lint', prepare)
        self.assertIn(':app:assembleDebugAndroidTest :app:ciPrefetchAndroidTestDependencies', prepare)
        condition = ("github.event_name == 'pull_request' || github.event_name == 'workflow_dispatch' || "
                     "startsWith(github.ref, 'refs/tags/v') || needs.page-size-16kb-scope.outputs.run == 'true'")
        self.assertEqual(4, prepare.count(condition))
        self.assertIn('name: device-gradle-build-cache', prepare)
        self.assertIn('build_cache_available:', prepare)
        self.assertIn('name: device-gradle-modules', prepare)
        self.assertIn('retention-days: 1', prepare)

    def test_device_jobs_wait_for_preparation_not_unit_or_lint(self):
        ordinary = self.job('room-device-test', 'focused-device-experiment')
        focused = self.job('focused-device-experiment', 'page-size-16kb-smoke')
        sixteen = self.workflow.split('  page-size-16kb-smoke:\n', 1)[1]
        for job in (ordinary, focused, sixteen):
            self.assertIn('prepare-device-tests', job)
            self.assertNotIn('needs: test-and-lint', job)
            self.assertIn('name: device-gradle-modules', job)
            self.assertIn('name: device-gradle-build-cache', job)
            self.assertIn('run-device-tests.sh', job)
        self.assertIn('needs: [page-size-16kb-scope, prepare-device-tests]', sixteen)
        self.assertIn('needs.prepare-device-tests.result == \'success\'', focused)


if __name__ == '__main__':
    unittest.main()
