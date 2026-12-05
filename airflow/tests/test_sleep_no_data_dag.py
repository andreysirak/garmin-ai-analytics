"""Verify the authenticated archive handoff for a no-data Sleep load."""

import json
import os
import subprocess
import sys
from pathlib import Path


def test_no_sleep_data_does_not_fail_the_dag_run(tmp_path):
    archive = tmp_path / "sleep" / "2026-11-09.json"
    archive.parent.mkdir()
    archive.write_text(json.dumps({
        "id": None,
        "userProfilePK": None,
        "calendarDate": None,
        "sleepTimeSeconds": None,
        "napTimeSeconds": None,
        "sleepWindowConfirmed": None,
        "deviceRemCapable": False,
        "retro": False,
    }), encoding="utf-8")
    (archive.parent / "_SUCCESS").touch()
    summary = tmp_path / "daily-summary" / "2026-11-09.json"
    summary.parent.mkdir()
    summary.write_text('{"userProfileId":12,"calendarDate":"2026-11-09"}', encoding="utf-8")
    (summary.parent / "_SUCCESS").touch()

    # Run with a fresh metadata DB and use the actual Sleep ingestion XCom handoff.
    result = subprocess.run(
        [sys.executable, "-c", """
import sys
from datetime import date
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
for source in ("sleep", "daily_summary"):
    ingestion = dag.get_task(f"ingest_{source}")
    ingestion.mount_path = str(root)
    ingestion.output_dir = str(root / source.replace("_", "-"))
    ingestion.retries = 0
dag.get_task("load_sleep_staging").retries = 0
with (
    patch.object(KubernetesPodOperator, "execute", return_value=None),
    patch.object(PostgresHook, "run") as run_sql,
):
    run = dag.test(
        run_conf={"date": "2026-11-09"},
        mark_success_pattern=r"(?!ingest_sleep$|ingest_daily_summary$|load_sleep_staging$).*",
    )
run_sql.assert_called_once()
assert run_sql.call_args.kwargs["parameters"] == (
    12, date(2026, 11, 9), (root / "sleep" / "2026-11-09.json").read_text(encoding="utf-8"),
)
assert run.get_task_instance("ingest_sleep").state == TaskInstanceState.SUCCESS
assert run.get_task_instance("load_sleep_staging").state == TaskInstanceState.SUCCESS
assert run.state == DagRunState.SUCCESS
""", str(tmp_path)],
        env={
            **os.environ,
            "AIRFLOW_HOME": str(tmp_path),
            "AIRFLOW_CONFIG": str(tmp_path / "airflow.cfg"),
            "AIRFLOW__CORE__DAGS_FOLDER": str(Path(__file__).resolve().parents[1] / "dags"),
            "AIRFLOW__CORE__LOAD_EXAMPLES": "False",
            "AIRFLOW__DATABASE__SQL_ALCHEMY_CONN": f"sqlite:///{tmp_path / 'airflow.db'}",
        },
        capture_output=True,
        check=False,
        text=True,
        timeout=45,
    )
    output = result.stdout + result.stderr
    assert result.returncode == 0, output
