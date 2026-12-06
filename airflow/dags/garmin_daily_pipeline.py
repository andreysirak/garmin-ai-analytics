"""Daily Garmin ingestion and JSONB staging for Summary V2 and Sleep."""

from __future__ import annotations

from datetime import datetime, timedelta

from airflow.providers.common.sql.operators.sql import SQLExecuteQueryOperator
from airflow.sdk import DAG, Param
from garmin_airflow_operators import (
    GarminDailySummaryV2CheckOperator,
    GarminJsonToPostgresOperator,
    GarminSleepCheckOperator,
)
from garmin_airflow_operators.garmin_json_to_postgres_operator import quote_identifier
from garmin_auth.operator import GarminAuthOperator
from garmin_data_ingestion import GarminIngestionOperator

MOUNT_PATH = "/data/raw/garmin"
STAGING_SCHEMA = "staging"
SLEEP_TABLE = "stg_garmin_sleep"
SUMMARY_V2_TABLE = "stg_garmin_daily_summary_v2"
# Prevent manual run configuration from redirecting setup or load.
SUMMARY_V2_PARAMS = {
    "schema_name": Param(STAGING_SCHEMA, const=STAGING_SCHEMA),
    "table_name": Param(SUMMARY_V2_TABLE, const=SUMMARY_V2_TABLE),
}
SLEEP_PARAMS = {
    "schema_name": Param(STAGING_SCHEMA, const=STAGING_SCHEMA),
    "table_name": Param(SLEEP_TABLE, const=SLEEP_TABLE),
}
PROCESSING_DATE = (
    "{{ (dag_run.conf.get('date', params.date) if dag_run and dag_run.conf else params.date) "
    "or ((dag_run.logical_date or dag_run.start_date).strftime('%Y-%m-%d') if dag_run else ds) }}"
)
ATTEMPT_PATH = PROCESSING_DATE + "/{{ ti.try_number }}"

with DAG(
    dag_id="garmin_daily_pipeline",
    description="Daily Garmin data pipeline",
    schedule="@daily",
    start_date=datetime(2026, 1, 1),
    catchup=False,
    params={
        "date": Param(
            default=None,
            type=["null", "string"],
            pattern=r"^\d{4}-\d{2}-\d{2}$",
            description="Optional YYYY-MM-DD date for a manual pipeline run",
        )
    },
    default_args={"retries": 2, "retry_delay": timedelta(minutes=1)},
    user_defined_filters={"quote_identifier": quote_identifier},
    max_active_runs=1,
    tags=["garmin", "pipeline", "ingestion", "kubernetes"],
) as dag:

    ensure_daily_summary_v2_staging = SQLExecuteQueryOperator(
        task_id="ensure_daily_summary_v2_staging",
        conn_id="garmin_analytics_schema",
        sql="sql/ensure_daily_summary_v2_staging.sql",
        params=SUMMARY_V2_PARAMS,
        autocommit=False,
        split_statements=False,
        do_xcom_push=False,
    )

    ensure_sleep_staging = SQLExecuteQueryOperator(
        task_id="ensure_sleep_staging",
        conn_id="garmin_analytics_schema",
        sql="sql/ensure_sleep_staging.sql",
        params=SLEEP_PARAMS,
        autocommit=False,
        split_statements=False,
        do_xcom_push=False,
    )

    ensure_garmin_token = GarminAuthOperator(
        task_id="ensure_garmin_token",
    )

    ingest_daily_summary_v2 = GarminIngestionOperator(
        task_id="ingest_daily_summary_v2",
        endpoint="/usersummary-service/v2/dailysummaries",
        output_dir=f"{MOUNT_PATH}/daily-summary-v2/{ATTEMPT_PATH}",
        mount_path=MOUNT_PATH,
        date=PROCESSING_DATE,
        query_params={"startDate": PROCESSING_DATE, "endDate": PROCESSING_DATE},
        image="garmin-daily-summary:local",
    )

    ingest_sleep = GarminIngestionOperator(
        task_id="ingest_sleep",
        endpoint="/sleep-service/sleep/dailySleep",
        output_dir=f"{MOUNT_PATH}/sleep/{ATTEMPT_PATH}",
        mount_path=MOUNT_PATH,
        date=PROCESSING_DATE,
        query_params={"date": PROCESSING_DATE},
        image="garmin-sleep:local",
    )

    check_daily_summary_v2_data = GarminDailySummaryV2CheckOperator(
        task_id="check_daily_summary_v2_data",
        json_file=ingest_daily_summary_v2.output_json_file,
        processing_date=PROCESSING_DATE,
        retries=0,
    )

    check_sleep_data = GarminSleepCheckOperator(
        task_id="check_sleep_data",
        json_file=ingest_sleep.output_json_file,
        processing_date=PROCESSING_DATE,
        retries=0,
    )

    load_daily_summary_v2_staging = GarminJsonToPostgresOperator(
        task_id="load_daily_summary_v2_staging",
        conn_id="garmin_analytics_loader",
        json_file=ingest_daily_summary_v2.output_json_file,
        sql="sql/daily_summary_v2_upsert.sql",
        params=SUMMARY_V2_PARAMS,
        parameters={
            "archive_sha256": check_daily_summary_v2_data.output,
            "source_archive": ingest_daily_summary_v2.output_json_file,
        },
        autocommit=False,
        do_xcom_push=False,
    )
    load_sleep_staging = GarminJsonToPostgresOperator(
        task_id="load_sleep_staging",
        conn_id="garmin_analytics_loader",
        json_file=ingest_sleep.output_json_file,
        sql="sql/sleep_upsert.sql",
        params=SLEEP_PARAMS,
        parameters={
            "archive_sha256": check_sleep_data.output,
            "processing_date": PROCESSING_DATE,
        },
        autocommit=False,
        do_xcom_push=False,
    )

    ensure_garmin_token >> [ingest_daily_summary_v2, ingest_sleep]

    ingest_daily_summary_v2 >> check_daily_summary_v2_data
    [ensure_daily_summary_v2_staging, check_daily_summary_v2_data] >> load_daily_summary_v2_staging

    ingest_sleep >> check_sleep_data
    [ensure_sleep_staging, check_sleep_data] >> load_sleep_staging
