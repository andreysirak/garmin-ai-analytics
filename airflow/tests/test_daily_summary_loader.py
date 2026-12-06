"""Inspect loader DAG configuration and rendered fields without executing tasks."""

from datetime import datetime
from types import SimpleNamespace
from unittest.mock import ANY, MagicMock, patch

import pytest
from airflow.exceptions import ParamValidationError
from airflow.providers.common.sql.operators.sql import SQLExecuteQueryOperator
from airflow.sdk.definitions.param import process_params
from garmin_airflow_operators import GarminJsonToPostgresOperator
from garmin_data_ingestion.operator import OUTPUT_JSON_FILE_XCOM_KEY


@pytest.mark.parametrize("source", ["daily_summary_v2", "sleep"])
def test_loader_configuration_and_dependencies(dag, source):
    task = dag.get_task(f"load_{source}_staging")
    assert type(task) is GarminJsonToPostgresOperator
    assert isinstance(task, SQLExecuteQueryOperator)
    ingestion = dag.get_task(f"ingest_{source}")
    assert task.json_file == ingestion.output_json_file
    assert task.json_file.operator is ingestion
    assert task.json_file.key == OUTPUT_JSON_FILE_XCOM_KEY
    assert task.conn_id == "garmin_analytics_loader"
    setup = dag.get_task(f"ensure_{source}_staging")
    assert setup.params["schema_name"] == task.params["schema_name"] == "staging"
    assert setup.params["table_name"] == task.params["table_name"] == f"stg_garmin_{source}"
    upstream = {f"ensure_{source}_staging", ingestion.task_id, f"check_{source}_data"}
    assert task.upstream_task_ids == upstream
    assert task.trigger_rule == "all_success"
    assert not task.downstream_task_ids
    assert task.do_xcom_push is False
    assert not hasattr(task, "source_task_id")
    assert not hasattr(task, "json_filename")


@pytest.mark.parametrize("source", ["daily_summary_v2", "sleep"])
@pytest.mark.parametrize("conf, logical_date, param_date, expected", [
    ({}, None, None, "2026-11-09"),
    ({}, datetime(2026, 11, 7), None, "2026-11-07"),
    ({"date": "2026-11-06"}, None, None, "2026-11-06"),
    ({"date": "2026-10-02"}, datetime(2026, 11, 7), "2026-11-01", "2026-10-02"),
    ({}, datetime(2026, 11, 7), "2026-11-01", "2026-11-01"),
    ({"other": True}, datetime(2026, 11, 7), "2026-11-01", "2026-11-01"),
])
def test_loader_and_ingestion_render_same_processing_date(
    dag, source, conf, logical_date, param_date, expected
):
    context = {
        "ti": SimpleNamespace(try_number=4, xcom_pull=MagicMock()),
        "dag_run": SimpleNamespace(
            conf=conf, logical_date=logical_date, start_date=datetime(2026, 11, 9, 12, 30)
        ),
        "params": {"date": param_date},
        "ds": logical_date.strftime("%Y-%m-%d") if logical_date else "",
    }
    loader = dag.get_task(f"load_{source}_staging")
    ingestion = dag.get_task(f"ingest_{source}")
    ingestion.render_template_fields(context, jinja_env=dag.get_template_env())
    archived_file = f"{ingestion.output_dir}/{ingestion.date}.json"
    check = dag.get_task(f"check_{source}_data")
    digest = "a" * 64
    results = {ingestion.task_id: archived_file, check.task_id: digest}
    context["ti"].xcom_pull.side_effect = lambda *, task_ids, **_: results[task_ids]
    context["ti"].try_number = 99
    context["params"].update(dict(loader.params))
    context["params"]["date"] = param_date
    env = dag.get_template_env()
    check.render_template_fields(context, jinja_env=env)
    loader.render_template_fields(context, jinja_env=env)
    assert check.processing_date == ingestion.date == expected
    assert loader.json_file == check.json_file == archived_file
    assert loader.json_file.endswith(f"/{expected}/4/{expected}.json")
    assert loader.parameters["archive_sha256"] == digest
    if source == "sleep":
        assert loader.parameters["processing_date"] == expected
    else:
        assert loader.parameters["source_archive"] == archived_file
    context["ti"].xcom_pull.assert_any_call(
        task_ids=ingestion.task_id, key=OUTPUT_JSON_FILE_XCOM_KEY, default=ANY, map_indexes=None,
    )


def test_setup_hands_configured_table_sql_to_mocked_hook(dag):
    setup = SQLExecuteQueryOperator(
        task_id="ensure_custom", conn_id="garmin_analytics_schema",
        sql="sql/ensure_daily_summary_v2_staging.sql", split_statements=False,
        params={"schema_name": "TestStaging", "table_name": "select"}, do_xcom_push=False,
    )
    context = {"params": dict(setup.params)}
    setup.render_template_fields(context, jinja_env=dag.get_template_env())
    assert 'CREATE TABLE IF NOT EXISTS "TestStaging"."select"' in " ".join(setup.sql.split())
    assert "SET LOCAL ROLE garmin_owner" in setup.sql
    assert "{{" not in setup.sql
    with patch.object(setup, "get_db_hook") as hook:
        setup.execute(context)
    hook.return_value.run.assert_called_once_with(
        sql=setup.sql, autocommit=False, parameters=None, handler=None,
        return_last=True, split_statements=False,
    )


INVALID_IDENTIFIERS = ["", "other.table", 'name"; DROP TABLE x; --', "x" * 64]


@pytest.mark.parametrize("parameter", ["schema_name", "table_name"])
@pytest.mark.parametrize("invalid", INVALID_IDENTIFIERS)
def test_setup_template_rejects_invalid_identifiers(dag, parameter, invalid):
    setup = dag.get_task("ensure_daily_summary_v2_staging")
    params = dict(setup.params)
    params[parameter] = invalid
    with pytest.raises(ValueError, match=parameter):
        setup.render_template_fields({"params": params}, jinja_env=dag.get_template_env())


@pytest.mark.parametrize("parameter", ["schema_name", "table_name"])
@pytest.mark.parametrize("invalid", INVALID_IDENTIFIERS)
def test_loader_rejects_invalid_identifiers(dag, parameter, invalid):
    loader = dag.get_task("load_daily_summary_v2_staging")
    params = dict(loader.params)
    params[parameter] = invalid
    with pytest.raises(ValueError, match=parameter):
        loader.render_template_fields({"params": params}, jinja_env=dag.get_template_env())


@pytest.mark.parametrize("parameter", ["schema_name", "table_name"])
def test_manual_run_cannot_override_setup_target(dag, monkeypatch, parameter):
    monkeypatch.setenv("AIRFLOW__CORE__DAG_RUN_CONF_OVERRIDES_PARAMS", "True")
    setup = dag.get_task("ensure_sleep_staging")
    with pytest.raises(ParamValidationError, match=parameter):
        process_params(dag, setup, {parameter: "different_target"}, suppress_exception=False)
