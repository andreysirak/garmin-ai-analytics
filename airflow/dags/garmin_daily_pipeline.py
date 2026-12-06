"""Daily Garmin ingestion and JSONB staging for Summary V2 and Sleep."""

from __future__ import annotations

from datetime import datetime, timedelta

from airflow.providers.common.sql.operators.sql import SQLExecuteQueryOperator
from airflow.sdk import DAG, Param
from garmin_airflow_operators import (
    # GarminDailySummaryLoadOperator,  # Restore when V1 staging is re-enabled.
    GarminDailySummaryV2CheckOperator,
    GarminDailySummaryV2LoadOperator,
    GarminSleepCheckOperator,
    GarminSleepLoadOperator,
)
from garmin_airflow_operators.json_archive_load_operator import quote_identifier
from garmin_auth.operator import GarminAuthOperator
from garmin_data_ingestion import GarminIngestionOperator

MOUNT_PATH = "/data/raw/garmin"
STAGING_SCHEMA = "staging"
SLEEP_TABLE = "stg_garmin_sleep"
SUMMARY_V2_TABLE = "stg_garmin_daily_summary_v2"
# SUMMARY_V1_TABLE = "stg_garmin_daily_summary"  # Restore when V1 staging is re-enabled.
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
    # ensure_daily_summary_staging = SQLExecuteQueryOperator(
    #     task_id="ensure_daily_summary_staging",
    #     conn_id="garmin_analytics_schema",
    #     sql="sql/ensure_daily_summary_staging.sql",
    #     params={
    #         "schema_name": Param(STAGING_SCHEMA, const=STAGING_SCHEMA),
    #         "table_name": Param(SUMMARY_V1_TABLE, const=SUMMARY_V1_TABLE),
    #     },
    #     autocommit=False,
    #     split_statements=False,
    #     do_xcom_push=False,
    # )

    # Fixed params keep manual run configuration from targeting a different table than the loader.
    ensure_daily_summary_v2_staging = SQLExecuteQueryOperator(
        task_id="ensure_daily_summary_v2_staging",
        conn_id="garmin_analytics_schema",
        sql="sql/ensure_daily_summary_v2_staging.sql",
        params={
            "schema_name": Param(STAGING_SCHEMA, const=STAGING_SCHEMA),
            "table_name": Param(SUMMARY_V2_TABLE, const=SUMMARY_V2_TABLE),
        },
        autocommit=False,
        split_statements=False,
        do_xcom_push=False,
    )
    ensure_sleep_staging = SQLExecuteQueryOperator(
        task_id="ensure_sleep_staging",
        conn_id="garmin_analytics_schema",
        sql="sql/ensure_sleep_staging.sql",
        params={
            "schema_name": Param(STAGING_SCHEMA, const=STAGING_SCHEMA),
            "table_name": Param(SLEEP_TABLE, const=SLEEP_TABLE),
        },
        autocommit=False,
        split_statements=False,
        do_xcom_push=False,
    )
    ensure_garmin_token = GarminAuthOperator(
        task_id="ensure_garmin_token",
    )
    # Sleep staging uses this same-run archive when userProfilePK is null.
    # ingest_daily_summary = GarminIngestionOperator(
    #     task_id="ingest_daily_summary",
    #     endpoint="/usersummary-service/usersummary/daily",
    #     output_dir=f"{MOUNT_PATH}/daily-summary/{ATTEMPT_PATH}",
    #     mount_path=MOUNT_PATH,
    #     date=PROCESSING_DATE,
    #     query_params={"calendarDate": PROCESSING_DATE},
    #     image="garmin-daily-summary:local",
    # )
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
    # load_daily_summary_staging = GarminDailySummaryLoadOperator(
    #     task_id="load_daily_summary_staging",
    #     json_file=ingest_daily_summary.output_json_file,
    #     processing_date=PROCESSING_DATE,
    #     postgres_conn_id="garmin_analytics_loader",
    #     schema_name=STAGING_SCHEMA,
    #     table_name=SUMMARY_V1_TABLE,
    # )

    load_daily_summary_v2_staging = GarminDailySummaryV2LoadOperator(
        task_id="load_daily_summary_v2_staging",
        json_file=ingest_daily_summary_v2.output_json_file,
        processing_date=PROCESSING_DATE,
        postgres_conn_id="garmin_analytics_loader",
        schema_name=STAGING_SCHEMA,
        table_name=SUMMARY_V2_TABLE,
    )
    load_sleep_staging = GarminSleepLoadOperator(
        task_id="load_sleep_staging",
        json_file=ingest_sleep.output_json_file,
        processing_date=PROCESSING_DATE,
        postgres_conn_id="garmin_analytics_loader",
        schema_name=STAGING_SCHEMA,
        table_name=SLEEP_TABLE,
    )
    check_daily_summary_v2_data = GarminDailySummaryV2CheckOperator(
        task_id="check_daily_summary_v2_data",
        json_file=ingest_daily_summary_v2.output_json_file,
        retries=0,
    )
    check_sleep_data = GarminSleepCheckOperator(
        task_id="check_sleep_data",
        json_file=ingest_sleep.output_json_file,
        retries=0,
    )

    ensure_garmin_token >> [ingest_daily_summary_v2, ingest_sleep]

    # [ensure_daily_summary_staging, ingest_daily_summary] >> load_daily_summary_staging

    ingest_daily_summary_v2 >> check_daily_summary_v2_data
    [ensure_daily_summary_v2_staging, check_daily_summary_v2_data] >> load_daily_summary_v2_staging

    ingest_sleep >> check_sleep_data
    [ensure_sleep_staging, check_sleep_data] >> load_sleep_staging
