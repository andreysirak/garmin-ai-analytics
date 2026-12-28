"""Exercise the local Make commands against fake CLIs, without deploying anything."""

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from credential_test_support import ROOT, private_json, synthetic_credentials

FAKE_CLI = r'''
import json, os, sys
from pathlib import Path
tool = Path(sys.argv[0]).name
args = sys.argv[1:]
with Path(os.environ["CALLS"]).open("a") as stream:
    stream.write(json.dumps({"tool": tool, "args": args}) + "\n")
state = json.loads(Path(os.environ["STATE"]).read_text())
if tool == "fake-make":
    sys.exit(1 if os.environ.get("FAIL_GOAL") in args else 0)
if tool == "kubectl":
    if args[:1] == ["patch"] and "--local" in args:
        print(Path(args[args.index("--filename") + 1]).read_text())
    elif "pv" in args:
        print(json.dumps({"items": state.get("volumes", [])}))
    elif "secret" in args:
        if os.environ.get("MISSING_SECRET"):
            sys.exit()
        if "airflow-simple-auth" in args:
            import base64
            print(base64.b64encode(b'{"admin":"synthetic-ui"}').decode())
        else:
            print(json.dumps({"data": {"password": "c3ludGhldGlj"}}))
    elif "get" in args:
        sys.exit(1 if os.environ.get("MISSING") else 0)
    elif "apply" in args or "create" in args:
        sys.exit()
    elif "rollout" in args:
        sys.exit(1 if os.environ.get("FAIL_ROLLOUT") else 0)
    else:
        sys.exit(90)
elif tool == "kind" and args[:2] == ["delete", "cluster"]:
    sys.exit()
elif tool == "psql":
    if "PGPASSWORD" not in os.environ:
        sys.exit("no password supplied")
    print("garmin_analytics|garmin_analytics")
elif tool == "docker" and args[0] == "exec":
    print(("airflow" if "airflow" in args[-1] else "garmin-analytics") + ":" + "1" * 32)
elif tool == "kind" and args[:2] == ["get", "clusters"]:
    print("synthetic" if state["exists"] else "")
elif tool == "kind" and args[:2] == ["get", "nodes"]:
    print("\n".join(state["names"]))
elif tool == "docker" and args[:1] == ["inspect"]:
    if os.environ.get("FAIL_INSPECT"):
        sys.exit(1)
    print(json.dumps([state["node"]]))
else:
    sys.exit(90)
'''


class StackCommandsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.bin = self.directory / "bin"
        self.bin.mkdir()
        for tool in ("fake-make", "kubectl", "kind", "docker", "helm", "psql"):
            executable = self.bin / tool
            executable.write_text(f"#!{sys.executable}\n" + FAKE_CLI)
            executable.chmod(0o700)
        self.storage = self.directory / "postgresql"
        self.configuration = {
            "kind": "Cluster", "apiVersion": "kind.x-k8s.io/v1alpha4", "name": "synthetic",
            "nodes": [{
                "role": "control-plane", "image": "kindest/node:synthetic",
                "extraMounts": [
                    {"hostPath": str(self.directory / "dags"), "containerPath": "/mnt/dags", "readOnly": True},
                    {"hostPath": str(self.directory / "raw"), "containerPath": "/mnt/raw"},
                    {"hostPath": str(self.storage / "airflow"), "containerPath": "/mnt/postgresql-airflow"},
                    {"hostPath": str(self.storage / "garmin-analytics"), "containerPath": "/mnt/postgresql-garmin-analytics"},
                ],
                "extraPortMappings": [
                    {"containerPort": 30080, "hostPort": 8080, "listenAddress": "127.0.0.1", "protocol": "TCP"},
                    {"containerPort": 30432, "hostPort": 5432, "listenAddress": "127.0.0.1", "protocol": "TCP"},
                ],
            }],
        }
        self.config_file = self.directory / "kind.json"
        self.config_file.write_text(json.dumps(self.configuration))
        self.state_file = self.directory / "state.json"
        self.state = {
            "exists": True, "names": ["synthetic-control-plane"],
            "node": {
                "Config": {"Image": "kindest/node:synthetic"},
                "Mounts": [{"Type": "bind", "Source": item["hostPath"],
                            "Destination": item["containerPath"], "RW": not item.get("readOnly", False)}
                           for item in self.configuration["nodes"][0]["extraMounts"]],
                "HostConfig": {"PortBindings": {
                    "30080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "8080"}],
                    "30432/tcp": [{"HostIp": "127.0.0.1", "HostPort": "5432"}],
                    "6443/tcp": [{"HostIp": "127.0.0.1", "HostPort": "65000"}],
                }},
            },
        }
        for item in self.configuration["nodes"][0]["extraMounts"]:
            Path(item["hostPath"]).mkdir(parents=True, exist_ok=True)
        for database in ("airflow", "garmin-analytics"):
            (self.storage / database / ".volume-id").write_text(database + ":" + "1" * 32 + "\n")
        self.credentials = private_json(self.directory / "credentials.json", synthetic_credentials())
        self.calls_file = self.directory / "calls.jsonl"
        self.environment = {
            **os.environ, "PATH": f"{self.bin}:{os.environ['PATH']}",
            "GARMIN_DATABASE_STORAGE_ROOT": str(self.storage),
            "STATE": str(self.state_file), "CALLS": str(self.calls_file),
        }

    def invoke(self, target, extra_environment=None, answer=""):
        self.state_file.write_text(json.dumps(self.state))
        self.calls_file.unlink(missing_ok=True)
        result = subprocess.run(
            ["make", "--no-print-directory", "-j4", target, "CLUSTER=synthetic",
             f"KIND_CONFIG={self.config_file}", f"CREDENTIALS_FILE={self.credentials}",
             f"AIRFLOW_CONNECTIONS_FILE={self.directory / 'absent-overrides.json'}",
             f"MAKE={self.bin / 'fake-make'}"],
            cwd=ROOT, env={**self.environment, **(extra_environment or {})},
            input=answer, capture_output=True, text=True, timeout=30,
        )
        calls = [json.loads(line) for line in self.calls_file.read_text().splitlines()] \
            if self.calls_file.exists() else []
        return result, calls

    def goals(self, calls):
        return [call["args"] for call in calls if call["tool"] == "fake-make"]

    def test_help_starts_with_bootstrap_lifecycle_and_access(self):
        result, calls = self.invoke("help")
        self.assertEqual(calls, [])
        sections = result.stdout.strip().split("\n\n")
        self.assertEqual([section.splitlines()[0] for section in sections[:3]],
                         ["BOOTSTRAP", "LIFECYCLE", "ACCESS"])
        commands = [line.split()[1] for line in result.stdout.splitlines() if line.startswith("  make ")]
        self.assertEqual(commands[:12], [
            "kuber", "postgres", "airflow", "chat", "destroy", "restart-chat", "restart-airflow",
            "restart-postgres", "chat-ui", "airflow-ui", "airflow-password", "postgresql-password",
        ])
        self.assertEqual(len(set(commands)), len(commands))
        self.assertIn("preserve verified host data", sections[1])
        self.assertIn("MAINTENANCE", sections[-1])
        for role in ("loader", "schema-manager"):
            self.assertRegex(sections[-1], rf"make postgresql-{role}-password +Rotate")
        for command in commands:
            self.assertIn(f"\n{command}:", (ROOT / "Makefile").read_text())

    def test_password_display_only_reads_the_requested_secret(self):
        for target, secret, value in (
            ("airflow-password", "airflow-simple-auth", "synthetic-ui"),
            ("postgresql-password", "garmin-postgresql", "synthetic"),
        ):
            with self.subTest(target=target):
                result, calls = self.invoke(target)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout.strip(), value)
                self.assertEqual(len(calls), 1)
                self.assertEqual(calls[0]["tool"], "kubectl")
                self.assertEqual(calls[0]["args"][4:7], ["get", "secret", secret])

    def test_deployments_never_run_an_earlier_stage(self):
        for target, release in (("postgres", "garmin-postgresql"), ("airflow", "airflow"), ("chat", "garmin-chat")):
            with self.subTest(target=target):
                result = subprocess.run(
                    ["make", "--no-print-directory", "-n", target, "CHAT_VALUES="], cwd=ROOT,
                    env=self.environment, capture_output=True, text=True, check=True)
                plan = result.stdout
                installs = [line for line in plan.splitlines() if "upgrade --install" in line]
                self.assertEqual(len(installs), 1)
                self.assertIn(f"--install {release} ", installs[0])
                self.assertNotIn("kind create", plan)
                self.assertNotIn("apply --scope", plan)
                if target == "postgres":
                    self.assertNotIn("docker build", plan)
                    self.assertNotIn("airflow-postgresql", plan)
                    self.assertIn("postgresql-roles", plan)
                else:
                    self.assertLess(plan.index("verify_postgresql_host.py"), plan.index("docker build"))
                if target == "airflow":
                    self.assertIn("import_airflow_connections.py", plan)
                    self.assertNotIn("garmin-chat", plan)

    def test_kuber_reuses_cluster_and_only_applies_namespaces_and_secrets(self):
        result, calls = self.invoke("kuber", {"MISSING_SECRET": "1"})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.goals(calls), [["cluster-ready", "database-storage-check"]])
        self.assertFalse(any(call["tool"] == "helm" or "delete" in call["args"] for call in calls))
        applied = [call["args"] for call in calls if "apply" in call["args"]]
        self.assertEqual(len(applied), 1)
        self.assertIn("infrastructure/kubernetes/base/namespaces.yaml", applied[0])
        self.assertEqual(sum("create" in call["args"] for call in calls), 10)

    def test_missing_secrets_never_trigger_bootstrap(self):
        for target in ("postgres", "airflow"):
            result, calls = self.invoke(target, {"MISSING_SECRET": "1"})
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("make kuber", result.stderr)
            self.assertEqual(self.goals(calls), [])
            self.assertTrue(all(call["tool"] == "kubectl" and "get" in call["args"] for call in calls))

    def test_fresh_checkout_can_start_with_no_cluster_or_prepared_directories(self):
        self.state["exists"] = False
        credentials = synthetic_credentials()
        credentials["airflow"]["fernet_key"] = ""
        private_json(self.credentials, credentials)
        for database in ("airflow", "garmin-analytics"):
            (self.storage / database / ".volume-id").unlink()
            (self.storage / database).rmdir()
        result, calls = self.invoke("kuber", {"MISSING_SECRET": "1"})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.goals(calls)[0], ["create-kind"])
        self.assertFalse(any(call["tool"] == "docker" for call in calls))

    def test_restart_scope_waits_and_connectivity(self):
        for target, workloads in {
            "restart-chat": ["deployment/garmin-chat-backend", "deployment/garmin-chat-frontend"],
            "restart-airflow": ["statefulset/airflow-scheduler", "deployment/airflow-dag-processor",
                                "deployment/airflow-api-server"],
            "restart-postgres": ["statefulset/garmin-postgresql"],
        }.items():
            with self.subTest(target=target):
                result, calls = self.invoke(target)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertTrue(all(call["tool"] in ("kubectl", "psql") for call in calls))
                rollouts = [call["args"] for call in calls if "rollout" in call["args"]]
                self.assertEqual(rollouts[0][5:], ["restart", *workloads])
                self.assertEqual([args[6] for args in rollouts[1:]], workloads)
                self.assertEqual(any(call["tool"] == "psql" for call in calls), target == "restart-postgres")
                result, calls = self.invoke(target, {"MISSING": "1"})
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(len(calls), 1)
                self.assertIn("get", calls[0]["args"])

    def test_destroy_checks_host_backing_and_requires_exact_cluster_name(self):
        mounts = self.state["node"]["Mounts"]
        mounts[0].update(Source=str(ROOT / "airflow/dags"), Destination="/mnt/airflow-dags")
        mounts[1].update(Source=str(ROOT / "data/raw/garmin"), Destination="/mnt/garmin-raw-data")
        volume = {"metadata": {"name": "test"}, "spec": {
            "claimRef": {"namespace": "garmin-analytics", "name": "garmin-postgresql-data"},
            "hostPath": {"path": "/mnt/postgresql-garmin-analytics"}}}
        self.state["volumes"] = [volume]
        for answer in ("", "yes", "synthetic"):
            result, calls = self.invoke("destroy", answer=answer + "\n")
            deletes = [call["args"] for call in calls if call["tool"] == "kind"]
            self.assertEqual(result.returncode == 0, answer == "synthetic", result.stderr)
            self.assertEqual(deletes, [["delete", "cluster", "--name", "synthetic"]] if answer == "synthetic" else [])
        volume["spec"]["hostPath"]["path"] = "/node-local"
        result, calls = self.invoke("destroy", answer="synthetic\n")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Unverified PV", result.stderr)
        self.assertFalse(any(call["tool"] == "kind" for call in calls))

    def test_creation_time_changes_fail_before_cluster_preparation(self):
        original = json.loads(json.dumps(self.state))
        for change in ("image", "mount", "readonly", "port", "topology"):
            self.state = json.loads(json.dumps(original))
            if change == "image":
                self.state["node"]["Config"]["Image"] = "kindest/node:old"
            elif change == "mount":
                self.state["node"]["Mounts"].pop()
            elif change == "readonly":
                self.state["node"]["Mounts"][1]["RW"] = False
            elif change == "port":
                self.state["node"]["HostConfig"]["PortBindings"]["30080/tcp"][0]["HostPort"] = "8081"
            else:
                self.state["names"].append("synthetic-worker")
            with self.subTest(change=change):
                result, calls = self.invoke("kuber")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Nothing was deleted", result.stderr)
                self.assertEqual(self.goals(calls), [])
                self.assertFalse(any("rollout" in call["args"] for call in calls))

    def test_partial_storage_or_missing_marker_is_never_prepared_automatically(self):
        (self.storage / "airflow" / ".volume-id").unlink()
        for exists in (True, False):
            self.state["exists"] = exists
            with self.subTest(exists=exists):
                result, calls = self.invoke("kuber", {"MISSING_SECRET": "1"})
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(self.goals(calls), [])

    def test_bad_credentials_stop_before_kind_inspection(self):
        for scope in ("postgresql", "airflow"):
            credentials = synthetic_credentials()
            credentials[scope] = {}
            private_json(self.credentials, credentials)
            with self.subTest(scope=scope):
                result, calls = self.invoke("kuber")
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, [])

    def test_unsupported_creation_options_stop_without_mutation(self):
        self.configuration["networking"] = {"podSubnet": "10.244.0.0/16"}
        self.config_file.write_text(json.dumps(self.configuration))
        result, calls = self.invoke("kuber")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("creation settings", result.stderr)
        self.assertEqual(self.goals(calls), [])
        self.assertFalse(any(call["tool"] == "docker" for call in calls))

    def test_missing_host_directory_stops_before_reapplying_configuration(self):
        (self.directory / "raw").rmdir()
        result, calls = self.invoke("kuber", {"MISSING_SECRET": "1"})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("host mount directory is missing", result.stderr)
        self.assertEqual(self.goals(calls), [])

    def test_lookup_and_target_failures_do_not_trigger_fallback_recreation(self):
        for environment in ({"FAIL_INSPECT": "1"}, {"FAIL_GOAL": "cluster-ready"}):
            with self.subTest(environment=environment):
                result, calls = self.invoke("kuber", environment)
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(any("apply" in call["args"] for call in calls))
                self.assertFalse(any("delete" in call["args"] for call in calls))

    def test_rollout_failure_stops_later_restarts(self):
        result, calls = self.invoke("restart-airflow", {"FAIL_ROLLOUT": "1"})
        self.assertNotEqual(result.returncode, 0)
        rollouts = [call for call in calls if "rollout" in call["args"]]
        self.assertEqual(len(rollouts), 1)


if __name__ == "__main__":
    unittest.main()
