"""Verify that missing data blocks only the corresponding staging loader."""

import json
import os
import subprocess
import sys
from pathlib import Path

import pytest


@pytest.mark.parametrize(("unavailable_source", "sleep_id", "profile_id"), [
    ("sleep", None, 12),
    ("sleep", 100, None),
    ("sleep", 100, False),
    ("daily_summary_v2", 100, 12),
])
def test_check_failure_blocks_only_its_staging_loader(
    tmp_path, unavailable_source, sleep_id, profile_id, summary_v2_record
):
    payloads = {
        "daily-summary-v2": {
            "data": [] if unavailable_source == "daily_summary_v2" else [summary_v2_record],
        },
        "sleep": {
            "id": sleep_id,
            "userProfilePK": profile_id,
            "calendarDate": "2026-11-09",
        },
    }
    for source, payload in payloads.items():
        directory = tmp_path / source
        directory.mkdir()
        (directory / "2026-11-09.json").write_text(json.dumps(payload), encoding="utf-8")
        (directory / "_SUCCESS").touch()

    # Use real task dependencies and ingestion XCom handoffs with isolated metadata.
    result = subprocess.run(
        [sys.executable, "-c", """
import sys
from hashlib import sha256
from pathlib import Path
from unittest.mock import patch

from airflow.configuration import conf
from airflow.dag_processing.dagbag import DagBag
from airflow.providers.cncf.kubernetes.operators.pod import KubernetesPodOperator
from airflow.providers.postgres.hooks.postgres import PostgresHook
from airflow.sdk import DagRunState, TaskInstanceState
from airflow.utils import db

db.initdb()
bag = DagBag(dag_folder=conf.get("core", "dags_folder"))
assert not bag.import_errors, bag.import_errors
dag = bag.dags["garmin_daily_pipeline"]
root = Path(sys.argv[1])
unavailable = sys.argv[2]
available = "sleep" if unavailable == "daily_summary_v2" else "daily_summary_v2"
for source in ("sleep", "daily_summary_v2"):
    ingestion = dag.get_task(f"ingest_{source}")
    ingestion.mount_path = str(root)
    ingestion.output_dir = str(root / source.replace("_", "-"))
for task in dag.tasks:
    task.retries = 0

with (
    patch.object(KubernetesPodOperator, "execute", return_value=None),
    patch.object(PostgresHook, "run") as run_sql,
):
    run = dag.test(
        run_conf={"date": "2026-11-09"},
        mark_success_pattern=r"^(ensure_garmin_token|ensure_.*_staging)$",
    )

def state(task_id):
    return run.get_task_instance(task_id).state

assert state(f"ingest_{unavailable}") == TaskInstanceState.SUCCESS
assert state(f"ingest_{available}") == TaskInstanceState.SUCCESS
assert state(f"check_{unavailable}_data") == TaskInstanceState.FAILED
assert state(f"load_{unavailable}_staging") == TaskInstanceState.UPSTREAM_FAILED
assert state(f"check_{available}_data") == TaskInstanceState.SUCCESS
assert state(f"load_{available}_staging") == TaskInstanceState.SUCCESS
assert run.state == DagRunState.FAILED

run_sql.assert_called_once()
parameters = run_sql.call_args.kwargs["parameters"]
archive = root / available.replace("_", "-") / "2026-11-09.json"
assert parameters["payload"] == archive.read_bytes().decode("utf-8")
assert parameters["archive_sha256"] == sha256(archive.read_bytes()).hexdigest()
assert not dag.get_task(f"load_{available}_staging").do_xcom_push
if available == "sleep":
    assert parameters["processing_date"] == "2026-11-09"
""", str(tmp_path), unavailable_source],
        env={
            **os.environ,
            "AIRFLOW_HOME": str(tmp_path),
            "AIRFLOW_CONFIG": str(tmp_path / "airflow.cfg"),
            "AIRFLOW__CORE__DAGS_FOLDER": str(Path(__file__).resolve().parents[1] / "dags"),
            "AIRFLOW__CORE__LOAD_EXAMPLES": "False",
            "AIRFLOW__DATABASE__SQL_ALCHEMY_CONN": f"sqlite:///{tmp_path / 'airflow.db'}",
            "AIRFLOW_CONN_GARMIN_ANALYTICS_LOADER": "postgres://garmin_loader@localhost/garmin_analytics",
        },
        capture_output=True,
        check=False,
        text=True,
        timeout=45,
    )
    output = result.stdout + result.stderr
    assert result.returncode == 0, output
