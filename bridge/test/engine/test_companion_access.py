"""Exercise the production access policy using synthetic identities on the host JVM."""
import pathlib
import subprocess
import tempfile
import unittest


class CompanionAccessTests(unittest.TestCase):
    def test_policy(self):
        bridge = pathlib.Path(__file__).resolve().parents[2]
        policy = bridge / "src/dev/apkbox/bridge/CompanionAccess.java"
        test = pathlib.Path(__file__).with_name("CompanionAccessTest.java")
        with tempfile.TemporaryDirectory() as output:
            subprocess.run(["javac", "--release", "11", "-d", output, policy, test], check=True)
            subprocess.run(["java", "-ea", "-cp", output,
                            "dev.apkbox.bridge.CompanionAccessTest"], check=True)
