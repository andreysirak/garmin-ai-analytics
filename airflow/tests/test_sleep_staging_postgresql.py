"""Run Sleep staging against a disposable database via GARMIN_STAGING_TEST_DSN."""

import json
import os
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
from unittest.mock import patch

import pytest
from airflow.dag_processing.dagbag import DagBag
from airflow.exceptions import AirflowException
from airflow.providers.common.sql.operators.sql import BaseHook
from airflow.providers.postgres.hooks.postgres import USE_PSYCOPG3, PostgresHook
from airflow.sdk import Connection
from psycopg2 import sql
from psycopg2.errors import CheckViolation, UniqueViolation

if USE_PSYCOPG3:
    from psycopg.errors import (
        InsufficientPrivilege,
        InvalidTextRepresentation,
        UntranslatableCharacter,
    )
else:
    from psycopg2.errors import (
        InsufficientPrivilege,
        InvalidTextRepresentation,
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
def sleep_staging(postgres, dag, request, tmp_path, run_staging_load):
    if renamed_table := getattr(request, "param", None):
        dag_source = Path(dag.fileloc)
        source = dag_source.read_text(encoding="utf-8")
        alternate_dag = tmp_path / dag_source.name
        alternate_dag.write_text(
            source.replace('SLEEP_TABLE = "stg_garmin_sleep"', f'SLEEP_TABLE = "{renamed_table}"'),
            encoding="utf-8",
        )
        (tmp_path / "sql").symlink_to(dag_source.parent / "sql", target_is_directory=True)
        dag_bag = DagBag(dag_folder=str(alternate_dag))
        assert not dag_bag.import_errors
        dag = dag_bag.dags[dag.dag_id]

    setup = dag.get_task("ensure_sleep_staging")
    target = sql.Identifier(setup.params["schema_name"], setup.params["table_name"])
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
        task = deepcopy(setup)
        context = {"params": dict(task.params)}
        task.render_template_fields(context, jinja_env=dag.get_template_env())
        task.execute(context)

    def load(archive, **kwargs):
        run_staging_load(dag, "sleep", archive, **kwargs)

    try:
        with patch.object(BaseHook, "get_connection", side_effect=connections.__getitem__):
            yield admin, ensure, load
    finally:
        admin.rollback()
        with admin.cursor() as cursor:
            cursor.execute(sql.SQL("DROP TABLE IF EXISTS {}").format(target))
        admin.commit()


def write_sleep_archive(tmp_path, payload, attempt=1):
    date = payload["calendarDate"] or "2026-11-09"
    directory = tmp_path / "sleep" / date / str(attempt)
    directory.mkdir(parents=True)
    archive = directory / f"{date}.json"
    archive.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    (directory / "_SUCCESS").touch()
    return archive


def sleep_rows(admin, table="stg_garmin_sleep"):
    with admin.cursor() as cursor:
        cursor.execute(
            sql.SQL("SELECT user_profile_id, calendar_date::text, payload "
                    "FROM {} ORDER BY user_profile_id, calendar_date").format(
                sql.Identifier("staging", table)
            )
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


@pytest.mark.parametrize("profile_id, payload, error", [(12, "{}", UniqueViolation),
                                                        (13, "[]", CheckViolation)])
def test_sleep_database_enforces_constraints(sleep_staging, profile_id, payload, error):
    admin, ensure, _ = sleep_staging
    ensure()
    with admin.cursor() as cursor:
        cursor.execute("INSERT INTO staging.stg_garmin_sleep VALUES (12, '2026-11-09', '{}')")
        with pytest.raises(error):
            cursor.execute(
                "INSERT INTO staging.stg_garmin_sleep VALUES (%s, '2026-11-09', %s::jsonb)",
                (profile_id, payload),
            )


@pytest.mark.parametrize("sleep_staging", ["select"], indirect=True)
def test_sleep_setup_and_load_follow_renamed_dag_table(sleep_staging, tmp_path, sleep_payload):
    admin, ensure, load = sleep_staging
    archive = write_sleep_archive(tmp_path, sleep_payload)
    ensure()
    load(archive)
    assert sleep_rows(admin, table="select") == [(12, "2026-11-09", sleep_payload)]
    with admin.cursor() as cursor:
        cursor.execute("SELECT to_regclass('staging.stg_garmin_sleep')")
        assert cursor.fetchone() == (None,)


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
    corrected["calendarDate"] = None
    correction = write_sleep_archive(tmp_path, corrected, attempt=2)
    corrected_bytes = correction.read_bytes()
    other_date = {**sleep_payload, "calendarDate": "2026-11-10"}
    load(write_sleep_archive(tmp_path, other_date), processing_date="2026-11-10")
    load(correction)
    load(write_sleep_archive(tmp_path, {**sleep_payload, "userProfilePK": 13}, attempt=3))
    assert sleep_rows(admin) == [
        (12, "2026-11-09", corrected),
        (12, "2026-11-10", other_date),
        (13, "2026-11-09", {**sleep_payload, "userProfilePK": 13}),
    ]
    assert archive.read_bytes() == original_bytes
    assert correction.read_bytes() == corrected_bytes


@pytest.mark.parametrize("invalid, message", [
    ({"userProfilePK": False, "calendarDate": None}, "must be a positive bigint"),
    ({"userProfilePK": None}, "userProfilePK is missing"),
    ({"calendarDate": "2026-11-08"}, "does not match resolved processing date"),
])
def test_invalid_sleep_response_cannot_change_staging(
    sleep_staging, tmp_path, sleep_payload, invalid, message
):
    admin, ensure, load = sleep_staging
    ensure()
    load(write_sleep_archive(tmp_path, sleep_payload))
    archive = write_sleep_archive(tmp_path, sleep_payload, attempt=2)
    archive.write_text(json.dumps({**sleep_payload, **invalid}), encoding="utf-8")
    original_bytes = archive.read_bytes()
    with pytest.raises(AirflowException, match=message):
        load(archive)
    assert sleep_rows(admin) == [(12, "2026-11-09", sleep_payload)]
    assert archive.read_bytes() == original_bytes


def test_sleep_cannot_stage_archive_changed_after_check(sleep_staging, tmp_path, sleep_payload):
    admin, ensure, load = sleep_staging
    ensure()
    archive = write_sleep_archive(tmp_path, sleep_payload)
    load(archive)
    checked_digest = sha256(archive.read_bytes()).hexdigest()
    archive.write_text(json.dumps({**sleep_payload, "userProfilePK": 99}), encoding="utf-8")

    with pytest.raises(InvalidTextRepresentation, match="invalid input syntax for type json"):
        load(archive, checked_digest=checked_digest)
    assert sleep_rows(admin) == [(12, "2026-11-09", sleep_payload)]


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
