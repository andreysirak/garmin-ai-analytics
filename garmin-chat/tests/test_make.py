"""Exercise the actual chat Make recipes with real Helm lint and simulated deployment CLIs."""

import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FAKE_CLI = """
import json, os, sys
from pathlib import Path
tool = Path(sys.argv[0]).name
with Path(os.environ['CHAT_TEST_CALLS']).open('a') as stream:
    stream.write(json.dumps({'tool': tool, 'args': sys.argv[1:]}) + '\\n')
fail = os.environ.get('CHAT_TEST_FAIL')
if tool == "helm" and sys.argv[1] == "lint" and fail != "helm":
    os.execv(os.environ["REAL_HELM"], ["helm", *sys.argv[1:]])
if tool == "kubectl":
    if "namespace" in sys.argv:
        print("namespace/garmin-analytics")
    if "secret" in sys.argv:
        import base64
        data = {"username": "garmin_chat_app", "password": "synthetic", "profile-id": "1"}
        print(json.dumps({"data": {k: base64.b64encode(v.encode()).decode() for k, v in data.items()}}))
    if "exec" in sys.argv:
        if "-w" in sys.argv:
            sys.exit(1)
        print("t")
if tool == "psql":
    if "PGPASSWORD" not in os.environ:
        sys.exit("no password supplied")
    print("garmin_analytics|garmin_analytics")
sys.exit(1 if fail == tool or (fail == 'helm-upgrade' and tool == 'helm' and 'upgrade' in sys.argv) else 0)
"""


class ChatMakeTest(unittest.TestCase):
    def invoke(self, missing_values=False, fail="", use_defaults=False, goal="chat",
               port_in_use=False, chat_port=None, values_text="ollama: {contextLength: 16384}\n"):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for tool in ("helm", "docker", "kind", "kubectl", "psql"):
                executable = root / tool
                executable.write_text(f"#!{sys.executable}\n" + FAKE_CLI)
                executable.chmod(0o700)
            lsof = root / "lsof"
            lsof.write_text(f"#!/bin/sh\nexit {0 if port_in_use else 1}\n")
            lsof.chmod(0o700)
            values = root / "values.yaml"
            if not missing_values:
                values.write_text(values_text)
            calls = root / "calls.jsonl"
            env = {**os.environ, "PATH": f"{root}:{os.environ['PATH']}", "CHAT_TEST_CALLS": str(calls),
                   "CHAT_TEST_FAIL": fail, "REAL_HELM": shutil.which("helm")}
            env.pop("CHAT_PORT", None)
            override = "CHAT_VALUES=" if use_defaults else f"CHAT_VALUES={values}"
            credentials = root / "credentials.json"
            credentials.write_text(json.dumps({"chat": {"profile_id": 1},
                                               "postgresql": {"garmin_chat_app_password": "synthetic"}}))
            credentials.chmod(0o600)
            command = ["make", "-j4", goal, override, f"CREDENTIALS_FILE={credentials}"]
            if chat_port is not None:
                command.append(f"CHAT_PORT={chat_port}")
            result = subprocess.run(command, cwd=ROOT,
                                    env=env, text=True, capture_output=True, check=False)
            return result, [json.loads(line) for line in calls.read_text().splitlines()] if calls.exists() else []

    def test_builds_loads_and_waits_for_install_and_model_without_forwarding_the_ui(self):
        result, calls = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(any("port-forward" in call["args"] or "restart" in call["args"] or
                             "airflow" in call["args"] for call in calls))
        calls = [call for call in calls if call["tool"] not in ("kubectl", "psql")]
        self.assertEqual([call["tool"] for call in calls],
                         ["helm", "docker", "docker", "kind", "helm"])
        lint = calls[0]["args"]
        self.assertEqual(lint[0], "lint")
        load = calls[3]["args"]
        self.assertEqual(load[:2], ["load", "docker-image"])
        self.assertIn("garmin-chat-frontend:local", load)
        self.assertIn("garmin-chat-backend:local", load)
        self.assertEqual(load[-2:], ["--name", "garmin-ai-analytics"])
        install = calls[4]["args"]
        self.assertIn("--reset-values", install)
        self.assertIn("localBootstrap=true", lint)
        self.assertIn("localBootstrap=true", install)
        self.assertEqual(lint[lint.index("-f") + 1], install[install.index("-f") + 1])
        for flag in ("upgrade", "--install", "garmin-analytics", "--wait", "--wait-for-jobs"):
            self.assertIn(flag, install)
        self.assertTrue(any(arg.startswith("buildId=") for arg in install))

    def test_custom_database_stops_at_real_helm_lint_before_any_cluster_or_sql_call(self):
        for key, value in {
            "existingSecret": "custom-reader",
            "usernameKey": "other-user",
            "passwordKey": "other-password",
            "profileIdKey": "other-profile",
            "url": "jdbc:postgresql://another-host:5432/other",
        }.items():
            with self.subTest(key=key):
                result, calls = self.invoke(values_text=f"localBootstrap: false\ndatabase:\n  {key}: {value}\n")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("default database", result.stderr)
                self.assertNotIn(value, result.stdout + result.stderr)
                self.assertEqual([(call["tool"], call["args"][0]) for call in calls], [("helm", "lint")])

    def test_model_context_resource_and_timeout_overrides_pass_the_database_guard(self):
        result, calls = self.invoke(values_text="""
ollama:
  model: tiny:quantized
  contextLength: 4096
  resources:
    limits: {memory: 4Gi}
chat: {modelTimeoutSeconds: 420}
database: {usernameKey: username}
""")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("upgrade", calls[-1]["args"])

    def test_missing_configuration_stops_before_any_tool(self):
        result, calls = self.invoke(missing_values=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, [])

    def test_default_deployment_does_not_require_any_local_values_file(self):
        result, calls = self.invoke(use_defaults=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        for call in calls:
            if call['tool'] == 'helm':
                self.assertNotIn('-f', call['args'])

    def test_database_unavailable_stops_before_image_build(self):
        result, calls = self.invoke(fail="psql")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(any(call["tool"] in ("docker", "kind") for call in calls))

    def test_failed_upgrade_does_not_start_forwarding(self):
        result, calls = self.invoke(fail="helm-upgrade")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(any("port-forward" in call["args"] for call in calls))

    def test_reconnecting_to_the_ui_does_not_build_or_deploy(self):
        result, calls = self.invoke(goal="chat-ui")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual([call["tool"] for call in calls], ["kubectl"])
        self.assertIn("port-forward", calls[0]["args"])

    def test_occupied_default_port_uses_a_free_port_after_deployment(self):
        result, calls = self.invoke(goal="chat-ui", port_in_use=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls[-1]["args"][-1], ":80")
        self.assertIn("Port 5173 is in use", result.stdout)
        self.assertIn("Forwarding from", result.stdout)

    def test_explicit_port_is_forwarded_as_requested(self):
        for port in (5173, 5174):
            with self.subTest(port=port):
                result, calls = self.invoke(goal="chat-ui", port_in_use=True, chat_port=port)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(calls[-1]["args"][-1], f"{port}:80")

    def test_lint_build_and_load_failures_stop_before_deployment(self):
        for fail, expected in [("helm", ["helm"]), ("docker", ["helm", "docker"]),
                               ("kind", ["helm", "docker", "docker", "kind"])]:
            with self.subTest(fail=fail):
                result, calls = self.invoke(fail=fail)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual([call["tool"] for call in calls if call["tool"] not in ("kubectl", "psql")], expected)
