"""Test original JSON binding and native SQL delegation."""

from unittest.mock import patch

import pytest
from airflow.exceptions import AirflowException
from airflow.providers.common.sql.operators.sql import SQLExecuteQueryOperator

from garmin_airflow_operators import GarminJsonToPostgresOperator


@pytest.mark.parametrize("source", ["sleep", "daily_summary_v2"])
def test_loader_binds_original_json_and_delegates(archive, source):
    original = archive.read_bytes()
    (archive.parent / "_SUCCESS").unlink()
    task = GarminJsonToPostgresOperator(
        task_id="load", sql=f"sql/{source}_upsert.sql", json_file=str(archive),
        conn_id="test", parameters={"archive_sha256": "a" * 64}, do_xcom_push=True,
    )
    assert isinstance(task, SQLExecuteQueryOperator)
    context = {}
    with patch.object(SQLExecuteQueryOperator, "execute") as native_execute:
        task.execute(context)
    native_execute.assert_called_once_with(context)
    assert task.parameters == {"archive_sha256": "a" * 64, "payload": original.decode("utf-8")}
    assert "%(payload)s" in task.sql
    assert original.decode("utf-8") not in task.sql
    assert not task.do_xcom_push
    assert not task.autocommit
    assert task.hook_params == {"log_sql": False}
    assert archive.read_bytes() == original


def test_missing_packaged_sql_fails_at_construction(archive):
    with pytest.raises(AirflowException, match="Cannot read packaged SQL resource"):
        GarminJsonToPostgresOperator(task_id="load", sql="missing.sql", json_file=str(archive))
