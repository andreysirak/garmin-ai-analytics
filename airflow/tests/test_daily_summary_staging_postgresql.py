"""Opt-in integration checks against a disposable, empty garmin_analytics database.

Set GARMIN_STAGING_TEST_DSN to its bootstrap-admin DSN. Never use a real database:
these tests install application roles and create/drop synthetic staging tables.
SQL runs via the real V1 operators and PostgresHook using the restricted
schema-manager/loader logins. V1 staging is temporarily disabled in the DAG.
"""

import json
import os
import secrets
from unittest.mock import patch

import pytest
from airflow.exceptions import AirflowException
from airflow.providers.common.sql.operators.sql import SQLExecuteQueryOperator
from airflow.providers.postgres.hooks.postgres import USE_PSYCOPG3

if USE_PSYCOPG3:
    from psycopg.errors import UntranslatableCharacter
else:
    from psycopg2.errors import UntranslatableCharacter

pytestmark = pytest.mark.skipif(
    not os.environ.get("GARMIN_STAGING_TEST_DSN"),
    reason="Requires a disposable PostgreSQL database via GARMIN_STAGING_TEST_DSN",
)
SCHEMA_NAME = "staging"
TABLE_NAME = "stg_garmin_daily_summary"
TABLE = f"{SCHEMA_NAME}.{TABLE_NAME}"


@pytest.fixture
def staging(postgres, parsed_dag):
    from airflow.providers.common.sql.operators.sql import BaseHook
    from airflow.sdk import Connection

    admin, password = postgres
    settings = admin.get_dsn_parameters()
    connection = Connection(
        conn_id="garmin_analytics_schema",
        conn_type="postgres",
        host=settings["host"],
        port=int(settings["port"]),
        schema="garmin_analytics",
        login="garmin_schema_manager",
        password=password,
    )
    task = SQLExecuteQueryOperator(
        task_id="ensure_daily_summary_staging",
        conn_id="garmin_analytics_schema",
        params={"schema_name": SCHEMA_NAME, "table_name": TABLE_NAME},
        sql="sql/ensure_daily_summary_staging.sql",
        autocommit=False,
        split_statements=False,
        do_xcom_push=False,
    )

    context = {"params": dict(task.params)}
    task.render_template_fields(context, jinja_env=parsed_dag.get_template_env())

    def execute():
        with patch.object(BaseHook, "get_connection", return_value=connection):
            task.execute(context)

    try:
        yield admin, execute
    finally:
        admin.rollback()
        with admin.cursor() as cursor:
            cursor.execute(f"DROP TABLE IF EXISTS {TABLE} CASCADE")
        admin.commit()


def table_snapshot(connection):
    """Capture schema, identity/ownership, constraints/indexes, and every synthetic row."""
    with connection.cursor() as cursor:
        cursor.execute("SELECT oid, relowner FROM pg_class WHERE oid = %s::regclass", (TABLE,))
        relation = cursor.fetchone()
        cursor.execute("SELECT attname, format_type(atttypid, atttypmod), attnotnull "
                       "FROM pg_attribute WHERE attrelid = %s::regclass "
                       "AND attnum > 0 AND NOT attisdropped ORDER BY attnum", (TABLE,))
        columns = cursor.fetchall()
        cursor.execute("SELECT conname, pg_get_constraintdef(oid) FROM pg_constraint "
                       "WHERE conrelid = %s::regclass ORDER BY conname", (TABLE,))
        constraints = cursor.fetchall()
        cursor.execute("SELECT indexrelid, pg_get_indexdef(indexrelid) FROM pg_index "
                       "WHERE indrelid = %s::regclass ORDER BY indexrelid", (TABLE,))
        indexes = cursor.fetchall()
        cursor.execute(f"SELECT to_jsonb(t) FROM {TABLE} t ORDER BY user_profile_id, calendar_date")
        rows = cursor.fetchall()
    return relation, columns, constraints, indexes, rows


def test_fresh_setup_preserves_full_response_and_supports_loader_upsert(staging, summary_payload):
    import psycopg2

    admin, execute = staging
    execute()
    with admin.cursor() as cursor:
        cursor.execute("SELECT tableowner FROM pg_tables WHERE schemaname = 'staging' "
                       "AND tablename = 'stg_garmin_daily_summary'")
        assert cursor.fetchone() == ("garmin_owner",)
        cursor.execute("SELECT column_name, data_type, is_nullable FROM information_schema.columns "
                       "WHERE table_schema = 'staging' AND table_name = 'stg_garmin_daily_summary' "
                       "ORDER BY ordinal_position")
        assert cursor.fetchall() == [
            ("user_profile_id", "bigint", "NO"),
            ("calendar_date", "date", "NO"),
            ("payload", "jsonb", "NO"),
        ]
        cursor.execute("SET SESSION AUTHORIZATION garmin_loader")
        cursor.execute(f"INSERT INTO {TABLE} (user_profile_id, calendar_date, payload) "
                       "VALUES (%s, %s, %s::jsonb)",
                       (12, "2026-11-09", json.dumps(summary_payload)))
        cursor.execute("RESET SESSION AUTHORIZATION")
    admin.commit()
    before = table_snapshot(admin)
    execute()
    execute()
    assert table_snapshot(admin) == before
    with admin.cursor() as cursor:
        cursor.execute(f"SELECT user_profile_id, calendar_date::text, payload FROM {TABLE}")
        assert cursor.fetchall() == [(12, "2026-11-09", summary_payload)]
        cursor.execute("SET SESSION AUTHORIZATION garmin_loader")
        corrected = {**summary_payload, "totalSteps": 8200}
        cursor.execute(f"INSERT INTO {TABLE} (user_profile_id, calendar_date, payload) "
                       "VALUES (%s, %s, %s::jsonb) "
                       "ON CONFLICT (user_profile_id, calendar_date) "
                       "DO UPDATE SET payload = EXCLUDED.payload",
                       (12, "2026-11-09", json.dumps(corrected)))
        cursor.execute(f"SELECT payload FROM {TABLE}")
        assert cursor.fetchall() == [(corrected,)]
        with pytest.raises(psycopg2.errors.InsufficientPrivilege):
            cursor.execute("SET ROLE garmin_owner")
    admin.rollback()


@pytest.mark.parametrize("payload", [[], [{}], "text", 42, True, None])
def test_non_object_payload_is_rejected(staging, payload):
    import psycopg2

    admin, execute = staging
    execute()
    with admin.cursor() as cursor:
        cursor.execute("SET SESSION AUTHORIZATION garmin_loader")
        with pytest.raises(psycopg2.errors.CheckViolation):
            cursor.execute(f"INSERT INTO {TABLE} (user_profile_id, calendar_date, payload) "
                           "VALUES (%s, %s, %s::jsonb)",
                           (12, "2026-11-09", json.dumps(payload)))


@pytest.mark.parametrize("column", ["user_profile_id", "calendar_date", "payload"])
def test_all_contract_columns_are_not_null(staging, column):
    import psycopg2

    admin, execute = staging
    execute()
    values = {"user_profile_id": 12, "calendar_date": "2026-11-09", "payload": "{}"}
    values[column] = None
    with admin.cursor() as cursor, pytest.raises(psycopg2.errors.NotNullViolation, match=column):
        cursor.execute(f"INSERT INTO {TABLE} (user_profile_id, calendar_date, payload) "
                       "VALUES (%s, %s, %s::jsonb)", tuple(values.values()))


def test_empty_object_is_allowed_without_metric_quality_checks(staging):
    admin, execute = staging
    execute()
    with admin.cursor() as cursor:
        cursor.execute(f"INSERT INTO {TABLE} (user_profile_id, calendar_date, payload) "
                       "VALUES (12, '2026-11-09', '{}'::jsonb)")
        cursor.execute(f"SELECT payload FROM {TABLE}")
        assert cursor.fetchall() == [({},)]


def test_setup_leaves_existing_table_with_schema_drift_and_rows_intact(staging, summary_payload):
    admin, execute = staging
    execute()
    with admin.cursor() as cursor:
        cursor.execute(f"ALTER TABLE {TABLE} ADD COLUMN existing_column text")
        cursor.execute(f"CREATE UNIQUE INDEX existing_unique ON {TABLE} (user_profile_id)")
        cursor.execute(
            f"INSERT INTO {TABLE} VALUES (12, '2026-11-09', %s::jsonb, 'keep me')",
            (json.dumps(summary_payload),),
        )
    admin.commit()
    before = table_snapshot(admin)
    execute()
    assert table_snapshot(admin) == before


@pytest.fixture
def loader(staging):
    """Real load operator -> Connection -> PostgresHook -> restricted login."""
    from airflow.providers.common.sql.operators.sql import BaseHook
    from airflow.sdk import Connection
    from garmin_airflow_operators import GarminDailySummaryLoadOperator
    from psycopg2 import sql

    admin, ensure_staging = staging
    ensure_staging()
    password = secrets.token_urlsafe(32)
    with admin.cursor() as cursor:
        cursor.execute(sql.SQL("ALTER ROLE garmin_loader PASSWORD {}").format(sql.Literal(password)))
    admin.commit()
    settings = admin.get_dsn_parameters()
    connection = Connection(
        conn_id="garmin_analytics_loader", conn_type="postgres",
        host=settings["host"], port=int(settings["port"]), schema="garmin_analytics",
        login="garmin_loader", password=password,
    )

    def execute(directory):
        task = GarminDailySummaryLoadOperator(
            task_id="load_daily_summary_staging",
            json_file=str(directory / "2026-11-09.json"),
            processing_date="2026-11-09",
            postgres_conn_id="garmin_analytics_loader",
            schema_name=SCHEMA_NAME,
            table_name=TABLE_NAME,
        )

        def get_connection(conn_id):
            assert conn_id == "garmin_analytics_loader"
            return connection

        with patch.object(BaseHook, "get_connection", side_effect=get_connection):
            task.execute({})

    return admin, execute


def write_loader_archive(tmp_path, payload, attempt=4):
    directory = tmp_path / "daily-summary/2026-11-09" / str(attempt)
    directory.mkdir(parents=True)
    path = directory / "2026-11-09.json"
    path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
    (directory / "_SUCCESS").touch()
    return path


def test_loader_inserts_replays_and_replaces_full_payload(loader, tmp_path, summary_payload):
    admin, execute = loader
    archive = write_loader_archive(tmp_path, summary_payload)
    original = archive.read_bytes()

    def rows():
        with admin.cursor() as cursor:
            cursor.execute(f"SELECT user_profile_id, calendar_date::text, payload FROM {TABLE}")
            return cursor.fetchall()

    execute(archive.parent)
    assert rows() == [(12, "2026-11-09", summary_payload)]
    execute(archive.parent)
    assert rows() == [(12, "2026-11-09", summary_payload)]

    corrected = {**summary_payload, "totalSteps": 9200, "newField": "Garmin's correction"}
    corrected.pop("unknownGarminField")
    corrected["bodyBatteryActivityEventList"] = [{"eventType": "REST", "bodyBatteryImpact": 5}]
    correction = write_loader_archive(tmp_path, corrected, attempt=5)
    corrected_bytes = correction.read_bytes()
    execute(correction.parent)
    assert rows() == [(12, "2026-11-09", corrected)]
    assert archive.read_bytes() == original
    assert correction.read_bytes() == corrected_bytes
    assert (archive.parent / "_SUCCESS").read_bytes() == b""


@pytest.mark.parametrize("bad_payload, error_type, message", [
    (b'{"userProfileId":', json.JSONDecodeError, "Expecting value"),
    (b'{"userProfileId":12,"calendarDate":"2026-11-08"}', AirflowException, "does not match"),
])
def test_loader_invalid_archive_cannot_write(
    loader, tmp_path, summary_payload, bad_payload, error_type, message
):
    from airflow.providers.postgres.hooks.postgres import PostgresHook

    admin, execute = loader
    archive = write_loader_archive(tmp_path, summary_payload)
    execute(archive.parent)
    before = table_snapshot(admin)
    invalid = write_loader_archive(tmp_path, {}, attempt=5)
    invalid.write_bytes(bad_payload)
    with patch.object(PostgresHook, "get_conn") as connect, \
         pytest.raises(error_type, match=message):
        execute(invalid.parent)
    connect.assert_not_called()
    assert table_snapshot(admin) == before
    assert invalid.read_bytes() == bad_payload


def test_loader_preserves_json_numeric_precision(loader, tmp_path, summary_payload):
    admin, execute = loader
    archive = write_loader_archive(tmp_path, summary_payload)
    precise = "0.12345678901234567890123456789"
    contents = archive.read_text().rstrip()[:-1] + ', "precise": ' + precise + "}\n"
    archive.write_text(contents)
    execute(archive.parent)
    with admin.cursor() as cursor:
        cursor.execute(f"SELECT payload ->> 'precise' FROM {TABLE}")
        assert cursor.fetchall() == [(precise,)]
    assert archive.read_text() == contents


def test_loader_database_rejection_preserves_committed_row_and_archives(loader, tmp_path, summary_payload):
    admin, execute = loader
    archive = write_loader_archive(tmp_path, summary_payload)
    original = archive.read_bytes()
    execute(archive.parent)
    before = table_snapshot(admin)
    # JSON permits NUL escapes, but PostgreSQL JSONB cannot store them.
    rejected = write_loader_archive(tmp_path, {**summary_payload, "unsupported": "\x00"}, attempt=5)
    rejected_bytes = rejected.read_bytes()
    with pytest.raises(UntranslatableCharacter):
        execute(rejected.parent)
    assert table_snapshot(admin) == before
    assert archive.read_bytes() == original
    assert rejected.read_bytes() == rejected_bytes
