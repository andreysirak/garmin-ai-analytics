"""Run Sleep staging against a disposable database via GARMIN_STAGING_TEST_DSN."""

import json
import os
from copy import deepcopy
from types import SimpleNamespace
from unittest.mock import patch

import pytest
from airflow.exceptions import AirflowException
from airflow.providers.common.sql.operators.sql import BaseHook
from airflow.providers.postgres.hooks.postgres import USE_PSYCOPG3, PostgresHook
from airflow.sdk import Connection
from psycopg2 import sql

if USE_PSYCOPG3:
    from psycopg.errors import (
        InsufficientPrivilege,
        RaiseException,
        UntranslatableCharacter,
    )
else:
    from psycopg2.errors import (
        InsufficientPrivilege,
        RaiseException,
        UntranslatableCharacter,
    )

pytestmark = pytest.mark.skipif(
    not os.environ.get("GARMIN_STAGING_TEST_DSN"),
    reason="Requires a disposable PostgreSQL database via GARMIN_STAGING_TEST_DSN",
)


@pytest.fixture
def sleep_payload():
    return {
        "id": 100,
        "userProfilePK": 12,
        "calendarDate": "2026-11-09",
        "sleepTimeSeconds": 27000,
        "sleepScores": {"overall": {"value": 80}},
        "sleepWindowConfirmed": True,
        "napTimeSeconds": None,
        "unknownGarminField": {"nested": [1, None, "æ"]},
    }


@pytest.fixture
def sleep_staging(postgres, dag):
    admin, password = postgres
    with admin.cursor() as cursor:
        cursor.execute(sql.SQL("ALTER ROLE garmin_loader PASSWORD {}").format(sql.Literal(password)))
    admin.commit()
    settings = admin.get_dsn_parameters()
    connections = {
        conn_id: Connection(
            conn_id=conn_id, conn_type="postgres", host=settings["host"],
            port=int(settings["port"]), schema="garmin_analytics",
            login=login, password=password,
        )
        for conn_id, login in (
            ("garmin_analytics_schema", "garmin_schema_manager"),
            ("garmin_analytics_loader", "garmin_loader"),
        )
    }

    def ensure():
        task = deepcopy(dag.get_task("ensure_sleep_staging"))
        context = {"task": task}
        task.render_template_fields(context, jinja_env=dag.get_template_env())
        task.execute(context)

    def load(archive, processing_date="2026-11-09", summary_archive=None):
        task = deepcopy(dag.get_task("load_sleep_staging"))
        archives = {
            "ingest_sleep": str(archive),
            "ingest_daily_summary": str(summary_archive) if summary_archive is not None else None,
        }
        context = {
            "ti": SimpleNamespace(
                xcom_pull=lambda *, task_ids, **_: archives[task_ids], try_number=99,
            ),
            "dag_run": SimpleNamespace(conf={"date": processing_date}),
            "params": {"date": None},
        }
        task.render_template_fields(context, jinja_env=dag.get_template_env())
        task.execute(context)

    try:
        with patch.object(BaseHook, "get_connection", side_effect=connections.__getitem__):
            yield admin, ensure, load
    finally:
        admin.rollback()
        with admin.cursor() as cursor:
            cursor.execute("DROP TABLE IF EXISTS staging.stg_garmin_sleep")
        admin.commit()


def write_sleep_archive(tmp_path, payload, attempt=1):
    date = payload["calendarDate"]
    directory = tmp_path / "sleep" / date / str(attempt)
    directory.mkdir(parents=True)
    archive = directory / f"{date}.json"
    archive.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    (directory / "_SUCCESS").touch()
    return archive


def sleep_rows(admin):
    with admin.cursor() as cursor:
        cursor.execute(
            "SELECT user_profile_id, calendar_date::text, payload "
            "FROM staging.stg_garmin_sleep ORDER BY user_profile_id, calendar_date"
        )
        return cursor.fetchall()


def test_sleep_staging_constraints_and_permissions(sleep_staging):
    admin, ensure, _ = sleep_staging
    ensure()
    with admin.cursor() as cursor:
        cursor.execute(
            "SELECT tableowner FROM pg_tables "
            "WHERE schemaname = 'staging' AND tablename = 'stg_garmin_sleep'"
        )
        assert cursor.fetchone() == ("garmin_owner",)
        cursor.execute(
            "SELECT column_name, data_type, is_nullable FROM information_schema.columns "
            "WHERE table_schema = 'staging' AND table_name = 'stg_garmin_sleep' "
            "ORDER BY ordinal_position"
        )
        assert cursor.fetchall() == [
            ("user_profile_id", "bigint", "NO"),
            ("calendar_date", "date", "NO"),
            ("payload", "jsonb", "NO"),
        ]
        cursor.execute(
            "SELECT pg_get_constraintdef(oid) FROM pg_constraint "
            "WHERE conrelid = 'staging.stg_garmin_sleep'::regclass"
        )
        assert {row[0] for row in cursor.fetchall()} == {
            "PRIMARY KEY (user_profile_id, calendar_date)",
            "CHECK ((jsonb_typeof(payload) = 'object'::text))",
        }
    hook = PostgresHook(postgres_conn_id="garmin_analytics_loader")
    with pytest.raises(InsufficientPrivilege):
        hook.run("ALTER TABLE staging.stg_garmin_sleep ADD COLUMN forbidden integer")


def test_sleep_setup_refuses_incompatible_schema(sleep_staging):
    admin, ensure, _ = sleep_staging
    ensure()
    with admin.cursor() as cursor:
        cursor.execute("ALTER TABLE staging.stg_garmin_sleep DROP CONSTRAINT stg_garmin_sleep_pkey")
    admin.commit()
    with pytest.raises(RaiseException, match="Schema migration required.*constraints"):
        ensure()


def test_sleep_load_replays_and_replaces_the_full_payload(sleep_staging, tmp_path, sleep_payload):
    admin, ensure, load = sleep_staging
    ensure()
    archive = write_sleep_archive(tmp_path, sleep_payload)
    original_bytes = archive.read_bytes()
    load(archive)
    ensure()
    load(archive)
    assert sleep_rows(admin) == [(12, "2026-11-09", sleep_payload)]

    corrected = {**sleep_payload, "id": 101, "sleepScores": {"overall": {"value": 86}}}
    corrected.pop("unknownGarminField")
    correction = write_sleep_archive(tmp_path, corrected, attempt=2)
    corrected_bytes = correction.read_bytes()
    other_profile = {**sleep_payload, "userProfilePK": 13}
    other_date = {**sleep_payload, "calendarDate": "2026-11-10"}
    load(write_sleep_archive(tmp_path, other_profile, attempt=3))
    load(write_sleep_archive(tmp_path, other_date), processing_date="2026-11-10")
    load(correction)
    assert sleep_rows(admin) == [
        (12, "2026-11-09", corrected),
        (12, "2026-11-10", other_date),
        (13, "2026-11-09", other_profile),
    ]
    assert archive.read_bytes() == original_bytes
    assert correction.read_bytes() == corrected_bytes


def test_no_data_is_staged_and_corrected_on_the_same_key(sleep_staging, tmp_path, sleep_payload):
    admin, ensure, load = sleep_staging
    ensure()
    summary = tmp_path / "daily-summary/2026-11-09/1/2026-11-09.json"
    summary.parent.mkdir(parents=True)
    summary.write_text('{"userProfileId":12,"calendarDate":"2026-11-09"}', encoding="utf-8")
    (summary.parent / "_SUCCESS").touch()

    archive = write_sleep_archive(tmp_path, sleep_payload)
    no_data = {
        "id": None,
        "userProfilePK": None,
        "calendarDate": None,
        "sleepTimeSeconds": None,
        "napTimeSeconds": None,
        "sleepWindowConfirmed": None,
        "deviceRemCapable": False,
        "retro": False,
    }
    archive.write_text(json.dumps(no_data), encoding="utf-8")
    original = archive.read_bytes()

    load(archive, summary_archive=summary)
    assert sleep_rows(admin) == [(12, "2026-11-09", no_data)]
    load(archive, summary_archive=summary)
    assert sleep_rows(admin) == [(12, "2026-11-09", no_data)]

    load(write_sleep_archive(tmp_path, sleep_payload, attempt=2), summary_archive=summary)
    assert sleep_rows(admin) == [(12, "2026-11-09", sleep_payload)]
    assert archive.read_bytes() == original


@pytest.mark.parametrize("invalid, error", [
    ({"userProfilePK": False, "calendarDate": None}, "userProfilePK"),
    ({"calendarDate": "2026-11-08"}, "does not match resolved processing date"),
])
def test_invalid_sleep_response_cannot_change_staging(
    sleep_staging, tmp_path, sleep_payload, invalid, error
):
    admin, ensure, load = sleep_staging
    ensure()
    load(write_sleep_archive(tmp_path, sleep_payload))
    archive = write_sleep_archive(tmp_path, sleep_payload, attempt=2)
    archive.write_text(json.dumps({**sleep_payload, **invalid}), encoding="utf-8")
    original_bytes = archive.read_bytes()
    with pytest.raises(AirflowException, match=error):
        load(archive)
    assert sleep_rows(admin) == [(12, "2026-11-09", sleep_payload)]
    assert archive.read_bytes() == original_bytes


def test_sleep_database_error_still_fails_load(sleep_staging, tmp_path, sleep_payload):
    admin, ensure, load = sleep_staging
    ensure()
    load(write_sleep_archive(tmp_path, sleep_payload))
    # A JSON string may contain an escaped NUL, which PostgreSQL JSONB rejects.
    archive = write_sleep_archive(tmp_path, {**sleep_payload, "unknownGarminField": "\x00"}, attempt=2)
    original_bytes = archive.read_bytes()
    with pytest.raises(UntranslatableCharacter):
        load(archive)
    assert sleep_rows(admin) == [(12, "2026-11-09", sleep_payload)]
    assert archive.read_bytes() == original_bytes
