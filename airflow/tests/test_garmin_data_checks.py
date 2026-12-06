import json
from types import SimpleNamespace
from unittest.mock import ANY, MagicMock

import pytest
from airflow.exceptions import AirflowException
from airflow.sdk import BaseOperator
from garmin_airflow_operators import (
    GarminDailySummaryV2CheckOperator,
    GarminSleepCheckOperator,
)
from garmin_airflow_operators.data_check_operator import GarminDataCheckOperator
from garmin_data_ingestion.operator import OUTPUT_JSON_FILE_XCOM_KEY


@pytest.mark.parametrize(("source", "operator"), [
    ("daily_summary_v2", GarminDailySummaryV2CheckOperator),
    ("sleep", GarminSleepCheckOperator),
])
def test_availability_checks_gate_staging_and_use_the_current_ingestion_attempt(
    dag, source, operator
):
    check = dag.get_task(f"check_{source}_data")
    ingestion = dag.get_task(f"ingest_{source}")
    assert isinstance(check, operator)
    assert isinstance(check, GarminDataCheckOperator)
    assert isinstance(check, BaseOperator)
    assert check.upstream_task_ids == {ingestion.task_id}
    assert check.downstream_task_ids == {f"load_{source}_staging"}
    assert check.json_file == ingestion.output_json_file
    assert check.trigger_rule == "all_success"
    assert check.retries == 0

    check_archive = f"/data/raw/garmin/{source.replace('_', '-')}/2026-11-09/4/2026-11-09.json"
    ti = SimpleNamespace(try_number=99, xcom_pull=MagicMock(return_value=check_archive))
    check.render_template_fields(
        {"ti": ti, "dag_run": None, "params": {"date": "2026-11-09"}},
        jinja_env=dag.get_template_env(),
    )
    assert check.json_file == check_archive
    ti.xcom_pull.assert_called_once_with(
        task_ids=ingestion.task_id, key=OUTPUT_JSON_FILE_XCOM_KEY, default=ANY, map_indexes=None,
    )


@pytest.fixture
def check_archive(tmp_path):
    path = tmp_path / "2026-11-09.json"
    (tmp_path / "_SUCCESS").touch()
    return path


@pytest.mark.parametrize("payload", [{"data": []}, {}, {"data": {"record": 1}}, {"data": None}])
def test_v2_rejects_empty_missing_or_invalid_data(check_archive, payload):
    check_archive.write_text(json.dumps(payload), encoding="utf-8")
    check = GarminDailySummaryV2CheckOperator(task_id="check_v2", json_file=str(check_archive), processing_date="2026-11-09")
    with pytest.raises(AirflowException, match="Daily Summary V2: no data available"):
        check.execute({})


def test_v2_accepts_populated_array(check_archive, summary_v2_record):
    check_archive.write_text(json.dumps({"data": [summary_v2_record]}), encoding="utf-8")
    check = GarminDailySummaryV2CheckOperator(task_id="check_v2", json_file=str(check_archive), processing_date="2026-11-09")
    check.execute({})


@pytest.mark.parametrize("payload", [{"id": None}, {}])
def test_sleep_rejects_null_or_missing_id(check_archive, payload):
    check_archive.write_text(json.dumps(payload), encoding="utf-8")
    check = GarminSleepCheckOperator(task_id="check_sleep", json_file=str(check_archive), processing_date="2026-11-09")
    with pytest.raises(AirflowException, match="Sleep: no data available"):
        check.execute({})


@pytest.mark.parametrize("payload", [{"id": 123}, {"id": 123, "userProfilePK": None}])
def test_sleep_rejects_missing_profile_id(check_archive, payload):
    check_archive.write_text(json.dumps(payload), encoding="utf-8")
    check = GarminSleepCheckOperator(task_id="check_sleep", json_file=str(check_archive), processing_date="2026-11-09")
    with pytest.raises(AirflowException, match="Sleep: userProfilePK is missing"):
        check.execute({})


@pytest.mark.parametrize("profile_id", [False, True, 0, -1, "12", 12.0, 2**63])
def test_sleep_rejects_invalid_profile_id(check_archive, profile_id):
    check_archive.write_text(json.dumps({"id": 123, "userProfilePK": profile_id}), encoding="utf-8")
    check = GarminSleepCheckOperator(task_id="check_sleep", json_file=str(check_archive), processing_date="2026-11-09")
    with pytest.raises(AirflowException, match="Sleep: userProfilePK must be a positive bigint"):
        check.execute({})


@pytest.mark.parametrize(("sleep_id", "profile_id"), [(123, 1), (0, 2**63 - 1)])
def test_sleep_accepts_non_null_id_and_valid_profile(check_archive, sleep_id, profile_id):
    check_archive.write_text(json.dumps({"id": sleep_id, "userProfilePK": profile_id, "calendarDate": "2026-11-09"}), encoding="utf-8")
    check = GarminSleepCheckOperator(task_id="check_sleep", json_file=str(check_archive), processing_date="2026-11-09")
    check.execute({})


@pytest.mark.parametrize("date_fields", [{}, {"calendarDate": "2026-02-30"}])
def test_sleep_rejects_missing_or_invalid_calendar_date(check_archive, date_fields):
    check_archive.write_text(
        json.dumps({"id": 123, "userProfilePK": 12, **date_fields}), encoding="utf-8",
    )
    check = GarminSleepCheckOperator(
        task_id="check_sleep", json_file=str(check_archive), processing_date="2026-11-09",
    )
    with pytest.raises(AirflowException, match="Sleep calendarDate must be a valid YYYY-MM-DD date"):
        check.execute({})


@pytest.mark.parametrize("operator", [GarminDailySummaryV2CheckOperator, GarminSleepCheckOperator])
@pytest.mark.parametrize(("failure", "message"), [
    ("missing_archive", "Cannot read JSON archive"),
    ("invalid_json", "Archive is not valid JSON"),
    ("missing_marker", "_SUCCESS"),
])
def test_checks_require_a_valid_completed_archive(check_archive, operator, failure, message):
    if failure == "invalid_json":
        check_archive.write_text("{", encoding="utf-8")
    elif failure == "missing_marker":
        check_archive.write_text('{"data": [{}], "id": 123}', encoding="utf-8")
        (check_archive.parent / "_SUCCESS").unlink()

    check = operator(task_id="check_data", json_file=str(check_archive), processing_date="2026-11-09")
    with pytest.raises(AirflowException, match=message):
        check.execute({})
