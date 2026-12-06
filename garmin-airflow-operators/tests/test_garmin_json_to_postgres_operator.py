"""Packaged SQL preparation and delegation to Airflow's native SQL operator."""

from unittest.mock import MagicMock, patch

import pytest
from airflow.exceptions import AirflowException
from airflow.providers.common.sql.operators.sql import SQLExecuteQueryOperator

from garmin_airflow_operators import GarminJsonToPostgresOperator
from garmin_airflow_operators import garmin_json_to_postgres_operator as loader_module


class SyntheticLoadOperator(GarminJsonToPostgresOperator):
    sql_package = "synthetic_sql_package"

    def prepare_parameters(self, payload, raw_json):
        return (payload["synthetic"], raw_json)


def test_base_requires_sql_resource_constructor_argument():
    with pytest.raises(TypeError, match="sql_resource"):
        GarminJsonToPostgresOperator(
            task_id="unconfigured", processing_date="2026-11-09",
            json_file="/tmp/response.json", postgres_conn_id="test",
            schema_name="test_staging", table_name="synthetic",
        )


def test_generic_operator_delegates_parameters_and_loads_subclass_sql(archive, context):
    archive.write_bytes(b'{"synthetic": "custom value"}\r\n')
    (archive.parent / "_SUCCESS").unlink()
    task = SyntheticLoadOperator(
        task_id="custom_load", processing_date="{{ ds }}",
        json_file=str(archive), postgres_conn_id="custom_postgres",
        schema_name="test_staging", table_name="synthetic",
        sql_resource="sql/synthetic.sql",
    )
    assert isinstance(task, SQLExecuteQueryOperator)
    task.render_template_fields(context)
    resource = MagicMock()
    resource.joinpath.return_value.read_text.return_value = "SELECT %s, %s::jsonb"
    with patch.object(loader_module.resources, "files", return_value=resource) as files, \
         patch.object(SQLExecuteQueryOperator, "execute") as native_execute:
        task.execute(context)
    files.assert_called_once_with("synthetic_sql_package")
    resource.joinpath.assert_called_once_with("sql/synthetic.sql")
    native_execute.assert_called_once_with(context)
    assert task.sql == "SELECT %s, %s::jsonb"
    assert task.parameters == ("custom value", archive.read_bytes().decode("utf-8"))
    assert task.conn_id == "custom_postgres"
    assert task.autocommit is False
    assert task.hook_params == {"log_sql": False}
    assert task.do_xcom_push is False
    context["ti"].xcom_pull.assert_not_called()
    context["ti"].xcom_push.assert_not_called()


def test_subclass_must_implement_payload_validation(archive, context):
    task = GarminJsonToPostgresOperator(
        task_id="incomplete", processing_date="2026-11-09",
        json_file=str(archive), postgres_conn_id="test",
        schema_name="test_staging", table_name="summary",
        sql_resource="sql/daily_summary_upsert.sql",
    )
    with patch.object(task, "get_db_hook") as hook, \
         pytest.raises(NotImplementedError, match="prepare_parameters"):
        task.execute(context)
    hook.assert_not_called()


@pytest.mark.parametrize("error", [FileNotFoundError(), UnicodeError(), ModuleNotFoundError()])
def test_missing_or_invalid_sql_fails_before_database(task, context, error):
    task.render_template_fields(context)
    resource = MagicMock()
    resource.joinpath.return_value.read_text.side_effect = error
    with patch.object(loader_module.resources, "files", return_value=resource), \
         patch.object(task, "get_db_hook") as hook, \
         pytest.raises(AirflowException, match="Cannot read packaged SQL resource"):
        task.execute(context)
    hook.assert_not_called()
