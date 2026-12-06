"""Run V2 staging against a disposable database via GARMIN_STAGING_TEST_DSN."""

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
from psycopg2.errors import CheckViolation, NotNullViolation, UniqueViolation

if USE_PSYCOPG3:
    from psycopg.errors import InsufficientPrivilege, RaiseException
else:
    from psycopg2.errors import InsufficientPrivilege, RaiseException

pytestmark = pytest.mark.skipif(
    not os.environ.get("GARMIN_STAGING_TEST_DSN"),
    reason="Requires a disposable PostgreSQL database via GARMIN_STAGING_TEST_DSN",
)


@pytest.fixture
def summary_v2_staging(postgres, parsed_dag):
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
    jinja_env = parsed_dag.get_template_env()

    def ensure():
        task = deepcopy(parsed_dag.get_task("ensure_daily_summary_v2_staging"))
        context = {"params": dict(task.params)}
        task.render_template_fields(context, jinja_env=jinja_env)
        task.execute(context)

    def load(archive):
        task = deepcopy(parsed_dag.get_task("load_daily_summary_v2_staging"))
        context = {
            "ti": SimpleNamespace(xcom_pull=lambda **_: str(archive), try_number=99),
            "dag_run": SimpleNamespace(conf={"date": "2026-11-09"}),
            "params": {"date": None},
        }
        task.render_template_fields(context, jinja_env=jinja_env)
        task.execute(context)

    try:
        with patch.object(BaseHook, "get_connection", side_effect=connections.__getitem__):
            yield admin, ensure, load
    finally:
        admin.rollback()
        with admin.cursor() as cursor:
            cursor.execute("DROP TABLE IF EXISTS staging.stg_garmin_daily_summary_v2")
        admin.commit()


def staged_rows(admin):
    with admin.cursor() as cursor:
        cursor.execute(
            "SELECT user_profile_id, calendar_date::text, payload, source_archive "
            "FROM staging.stg_garmin_daily_summary_v2 ORDER BY user_profile_id, calendar_date"
        )
        return cursor.fetchall()


def test_v2_staging_constraints_and_permissions(summary_v2_staging):
    admin, ensure, _ = summary_v2_staging
    ensure()
    with admin.cursor() as cursor:
        cursor.execute(
            "SELECT tableowner FROM pg_tables "
            "WHERE schemaname = 'staging' AND tablename = 'stg_garmin_daily_summary_v2'"
        )
        assert cursor.fetchone() == ("garmin_owner",)
        cursor.execute(
            "SELECT column_name, data_type, is_nullable FROM information_schema.columns "
            "WHERE table_schema = 'staging' AND table_name = 'stg_garmin_daily_summary_v2' "
            "ORDER BY ordinal_position"
        )
        assert cursor.fetchall() == [
            ("user_profile_id", "bigint", "NO"),
            ("calendar_date", "date", "NO"),
            ("payload", "jsonb", "NO"),
            ("source_archive", "text", "NO"),
        ]
        cursor.execute(
            "SELECT pg_get_constraintdef(oid) FROM pg_constraint "
            "WHERE conrelid = 'staging.stg_garmin_daily_summary_v2'::regclass"
        )
        assert {row[0] for row in cursor.fetchall()} == {
            "PRIMARY KEY (user_profile_id, calendar_date)",
            "CHECK ((jsonb_typeof(payload) = 'object'::text))",
        }
    hook = PostgresHook(postgres_conn_id="garmin_analytics_loader")
    with pytest.raises(InsufficientPrivilege):
        hook.run("ALTER TABLE staging.stg_garmin_daily_summary_v2 ADD COLUMN forbidden integer")
    with pytest.raises(InsufficientPrivilege):
        hook.run("SET ROLE garmin_owner")


@pytest.mark.parametrize("payload, source_archive, error", [
    ("{}", "duplicate.json", UniqueViolation),
    ("[]", "invalid.json", CheckViolation),
    ("{}", None, NotNullViolation),
])
def test_v2_database_enforces_constraints(summary_v2_staging, payload, source_archive, error):
    admin, ensure, _ = summary_v2_staging
    ensure()
    with admin.cursor() as cursor:
        cursor.execute(
            "INSERT INTO staging.stg_garmin_daily_summary_v2 "
            "VALUES (12, '2026-11-09', '{}', 'original.json')"
        )
        profile_id = 12 if error is UniqueViolation else 13
        with pytest.raises(error):
            cursor.execute(
                "INSERT INTO staging.stg_garmin_daily_summary_v2 "
                "VALUES (%s, '2026-11-09', %s::jsonb, %s)",
                (profile_id, payload, source_archive),
            )


def test_v2_loads_all_records_and_replays_corrections(
    summary_v2_staging, write_summary_v2_archive, summary_v2_record
):
    admin, ensure, load = summary_v2_staging
    ensure()
    second = {**summary_v2_record, "userProfilePk": 2**63 - 1,
              "uuid": "123e4567-e89b-12d3-a456-426655440001"}
    archive = write_summary_v2_archive({
        "data": [summary_v2_record, second],
        "unknownEnvelopeField": "archived only",
    })
    # Add a numeric value that would lose precision if reserialized from a Python float.
    archive.write_bytes(archive.read_bytes().replace(
        b'"value": 7491', b'"value": 7491, "precision": 0.123456789123456789', 1,
    ))
    original = archive.read_bytes()
    first = {**summary_v2_record, "movement": {
        **summary_v2_record["movement"],
        "steps": {"value": 7491, "precision": 0.123456789123456789},
    }}
    expected = [
        (6201083, "2026-11-09", first, str(archive)),
        (2**63 - 1, "2026-11-09", second, str(archive)),
    ]
    load(archive)
    ensure()
    load(archive)
    assert staged_rows(admin) == expected
    with admin.cursor() as cursor:
        cursor.execute(
            "SELECT payload #>> '{movement,steps,precision}' "
            "FROM staging.stg_garmin_daily_summary_v2 WHERE user_profile_id = 6201083"
        )
        assert cursor.fetchone() == ("0.123456789123456789",)

    corrected = {**summary_v2_record, "movement": {"steps": {"value": 0}}}
    corrected.pop("unknown")
    correction = write_summary_v2_archive({"data": [corrected]}, attempt=2)
    load(correction)
    load(correction)
    assert staged_rows(admin) == [
        (6201083, "2026-11-09", corrected, str(correction)),
        expected[1],
    ]
    assert archive.read_bytes() == original


def test_empty_response_loads_zero_rows_and_preserves_existing_records(
    summary_v2_staging, write_summary_v2_archive, summary_v2_record
):
    admin, ensure, load = summary_v2_staging
    ensure()
    empty = write_summary_v2_archive({"data": []})
    load(empty)
    assert staged_rows(admin) == []

    archive = write_summary_v2_archive({"data": [summary_v2_record]}, attempt=2)
    load(archive)
    load(empty)
    assert staged_rows(admin) == [(6201083, "2026-11-09", summary_v2_record, str(archive))]


def test_v2_check_uses_current_archive_even_when_an_older_row_exists(
    summary_v2_staging, write_summary_v2_archive, summary_v2_record, dag
):
    admin, ensure, load = summary_v2_staging
    ensure()

    def check(archive):
        task = deepcopy(dag.get_task("check_daily_summary_v2_data"))
        context = {"ti": SimpleNamespace(xcom_pull=lambda **_: str(archive))}
        task.render_template_fields(context, jinja_env=dag.get_template_env())
        task.execute(context)

    empty = write_summary_v2_archive({"data": []})
    with pytest.raises(AirflowException, match="Daily Summary V2: no data available"):
        check(empty)

    present = write_summary_v2_archive({"data": [summary_v2_record]}, attempt=2)
    check(present)
    load(present)

    current = write_summary_v2_archive({"data": []}, attempt=3)
    with pytest.raises(AirflowException, match="Daily Summary V2: no data available"):
        check(current)
    assert staged_rows(admin) == [(6201083, "2026-11-09", summary_v2_record, str(present))]


def test_duplicate_response_cannot_change_staging(
    summary_v2_staging, write_summary_v2_archive, summary_v2_record
):
    admin, ensure, load = summary_v2_staging
    ensure()
    archive = write_summary_v2_archive({"data": [summary_v2_record]})
    load(archive)
    corrected = {**summary_v2_record, "movement": {"steps": {"value": 0}}}
    duplicate = write_summary_v2_archive({"data": [corrected, summary_v2_record]}, attempt=2)
    with pytest.raises(AirflowException, match="duplicate userProfilePk/calendarDate key"):
        load(duplicate)
    assert staged_rows(admin) == [(6201083, "2026-11-09", summary_v2_record, str(archive))]


def test_database_failure_rolls_back_the_whole_response(
    summary_v2_staging, write_summary_v2_archive, summary_v2_record
):
    admin, ensure, load = summary_v2_staging
    ensure()
    archive = write_summary_v2_archive({"data": [summary_v2_record]})
    load(archive)
    with admin.cursor() as cursor:
        cursor.execute("""
            CREATE OR REPLACE FUNCTION staging.reject_v2_test_record() RETURNS trigger
            LANGUAGE plpgsql AS $$
            BEGIN
                IF NOT EXISTS (
                    SELECT FROM staging.stg_garmin_daily_summary_v2
                    WHERE user_profile_id = 6201083 AND payload ->> 'testCorrection' = 'true'
                ) THEN
                    RAISE EXCEPTION 'Expected the earlier correction to be visible';
                END IF;
                RAISE EXCEPTION 'Synthetic failure after earlier correction';
            END
            $$;
            CREATE TRIGGER reject_v2_test_record
            BEFORE INSERT ON staging.stg_garmin_daily_summary_v2
            FOR EACH ROW WHEN (NEW.user_profile_id = 6201084)
            EXECUTE FUNCTION staging.reject_v2_test_record();
        """)
    admin.commit()
    corrected = {**summary_v2_record, "testCorrection": True}
    second = {**summary_v2_record, "userProfilePk": 6201084,
              "uuid": "123e4567-e89b-12d3-a456-426655440001"}
    correction = write_summary_v2_archive({"data": [corrected, second]}, attempt=2)
    with pytest.raises(RaiseException, match="Synthetic failure after earlier correction"):
        load(correction)
    assert staged_rows(admin) == [(6201083, "2026-11-09", summary_v2_record, str(archive))]
