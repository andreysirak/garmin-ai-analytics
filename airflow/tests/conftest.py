import json
import os
import secrets
from copy import deepcopy
from pathlib import Path
from types import SimpleNamespace

import pytest
from airflow.dag_processing.dagbag import DagBag


@pytest.fixture(scope="module")
def parsed_dag():
    dag_bag = DagBag(dag_folder=str(Path(__file__).parents[1] / "dags"))
    assert not dag_bag.import_errors
    return dag_bag.dags["garmin_daily_pipeline"]


@pytest.fixture
def dag(parsed_dag):
    return deepcopy(parsed_dag)


@pytest.fixture
def summary_payload():
    return {
        "userProfileId": 12,
        "calendarDate": "2026-11-09",
        "totalSteps": 8100,
        "lastSyncTimestampGMT": "2026-11-09T17:18:29.941Z",
        "wellnessStartTimeLocal": "2026-11-09T00:00:00.0",
        "bodyBatteryDynamicFeedbackEvent": {
            "eventTimestampGmt": "2026-11-09T15:33:19.567Z", "bodyBatteryLevel": "HIGH",
        },
        "endOfDayBodyBatteryDynamicFeedbackEvent": {"bodyBatteryLevel": "LOW"},
        "bodyBatteryActivityEventList": [{"eventType": "ACTIVITY", "bodyBatteryImpact": -8}],
        "unknownGarminField": {"nested": [1, None, "preserved"]},
    }


@pytest.fixture
def summary_v2_record():
    return {
        "uuid": "123e4567-e89b-12d3-a456-426655440000",
        "userProfilePk": 6201083,
        "calendarDate": "2026-11-09",
        "includesWellnessData": True,
        "includesActivityData": False,
        "movement": {"steps": {"value": 7491}, "activeMinutes": {"value": 0}},
        "calories": {},
        "stress": None,
        "unknown": {"nested": [0, None, "café", {"value": True}]},
    }


@pytest.fixture
def write_summary_v2_archive(tmp_path):
    def write(payload, attempt=1):
        directory = tmp_path / "daily-summary-v2" / "2026-11-09" / str(attempt)
        directory.mkdir(parents=True)
        archive = directory / "2026-11-09.json"
        archive.write_bytes((json.dumps(payload, ensure_ascii=False, indent=2) + "\r\n").encode())
        (directory / "_SUCCESS").touch()
        return archive

    return write


@pytest.fixture
def run_staging_load():
    def load(dag, source, archive, *, processing_date="2026-11-09", checked_digest=None):
        check = deepcopy(dag.get_task(f"check_{source}_data"))
        task = deepcopy(dag.get_task(f"load_{source}_staging"))
        outputs = {f"ingest_{source}": str(archive)}
        context = {
            "ti": SimpleNamespace(xcom_pull=lambda *, task_ids, **_: outputs[task_ids]),
            "dag_run": SimpleNamespace(conf={"date": processing_date}),
            "params": dict(task.params),
        }
        jinja_env = dag.get_template_env()
        if checked_digest is None:
            check.render_template_fields(context, jinja_env=jinja_env)
            checked_digest = check.execute(context)
        outputs[check.task_id] = checked_digest
        task.render_template_fields(context, jinja_env=jinja_env)
        task.execute(context)

    return load


@pytest.fixture(scope="module")
def postgres():
    import psycopg2
    from psycopg2 import sql

    with psycopg2.connect(os.environ["GARMIN_STAGING_TEST_DSN"]) as connection:
        with connection.cursor() as cursor:
            cursor.execute("SELECT current_database(), to_regnamespace('staging')")
            assert cursor.fetchone() == ("garmin_analytics", None), "Use an empty test database"
            roles_path = Path(__file__).resolve().parents[2] / "infrastructure/postgresql/roles.sql"
            roles = roles_path.read_text()
            roles = "\n".join(line for line in roles.splitlines() if not line.startswith("\\"))
            cursor.execute(roles)
            # Reapplying bootstrap must not reset passwords or remove schema-owner membership.
            cursor.execute(roles)
            password = secrets.token_urlsafe(32)
            cursor.execute(sql.SQL("ALTER ROLE garmin_schema_manager PASSWORD {}").format(
                sql.Literal(password)
            ))
        connection.commit()
        try:
            yield connection, password
        finally:
            connection.rollback()
            with connection.cursor() as cursor:
                cursor.execute("DROP SCHEMA staging CASCADE")
            connection.commit()
