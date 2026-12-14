import os
from pathlib import Path
import subprocess
import tempfile
import unittest


CI = Path(__file__).resolve().parents[1]
WRAPPER = CI.parents[1] / ("gradlew.bat" if os.name == "nt" else "gradlew")


class ConsumerGraphTest(unittest.TestCase):
    def test_requires_project_dependency_on_consumers_compile_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name in ["msal", "common/common", "common/common4j", "unrelated"]:
                (root / name).mkdir(parents=True)
            (root / "settings.gradle").write_text("""
                include ':msal', ':common', ':common4j', ':unrelated'
                project(':common').projectDir = file('common/common')
                project(':common4j').projectDir = file('common/common4j')
            """)
            (root / "build.gradle").write_text("""
                subprojects { apply plugin: 'java-library' }
                project(':common') { dependencies { api project(':common4j') } }
                project(':msal') {
                    configurations { localDebugCompileClasspath { extendsFrom implementation } }
                    dependencies { implementation project(findProperty('other') ? ':unrelated' : ':common') }
                    tasks.register('compileLocalDebugJavaWithJavac', JavaCompile) {
                        classpath = configurations.localDebugCompileClasspath
                        destinationDirectory = layout.buildDirectory.dir('classes/local')
                        // Presence elsewhere in the graph isn't proof that MSAL consumes Common.
                        dependsOn ':common:compileJava'
                    }
                }
            """)
            cmd = [str(WRAPPER), "--offline", "--console=plain", "-q",
                   "-I", str(CI / "verify-consumer.gradle"), "-PverifyConsumer=msal",
                   ":msal:compileLocalDebugJavaWithJavac"]
            ok = subprocess.run(cmd, cwd=root, text=True, capture_output=True)
            self.assertEqual(ok.returncode, 0, ok.stderr)
            bad = subprocess.run(cmd + ["-Pother=true"], cwd=root, text=True, capture_output=True)
            self.assertNotEqual(bad.returncode, 0)
            self.assertIn("must resolve project :common", bad.stderr)


if __name__ == "__main__":
    unittest.main()
