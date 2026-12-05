"""Validate the Personal API dailySleep key and bind the original response."""

import json
from datetime import date
from pathlib import Path
from unittest.mock import patch

import pytest
from airflow.exceptions import AirflowException

from garmin_airflow_operators import GarminSleepLoadOperator
from garmin_airflow_operators import json_archive_load_operator as loader_module


@pytest.fixture
def no_data_payload():
    return {
        "id": None,
        "userProfilePK": None,
        "calendarDate": None,
        "sleepTimeSeconds": None,
        "napTimeSeconds": None,
        "sleepWindowConfirmed": None,
        "deviceRemCapable": False,
        "retro": False,
    }


@pytest.fixture
def sleep_task(tmp_path):
    (tmp_path / "sleep").mkdir()
    (tmp_path / "daily-summary").mkdir()
    return GarminSleepLoadOperator(
        task_id="load_sleep_staging",
        processing_date="2026-11-09",
        json_file=str(tmp_path / "sleep/2026-11-09.json"),
        summary_json_file=str(tmp_path / "daily-summary/2026-11-09.json"),
        postgres_conn_id="synthetic_loader",
    )


@pytest.mark.parametrize("profile_id", [False, True, 0, -1, "12", 12.0, 2**63])
def test_sleep_requires_a_positive_bigint_profile_key(sleep_task, profile_id):
    payload = {"userProfilePK": profile_id, "calendarDate": "2026-11-09"}
    with pytest.raises(AirflowException, match="userProfilePK.*positive bigint"):
        sleep_task.prepare_parameters(payload, json.dumps(payload))


@pytest.mark.parametrize("source_date", [20261109, "20261109", "2026-02-30"])
def test_sleep_requires_an_iso_calendar_date(sleep_task, source_date):
    payload = {"userProfilePK": 12, "calendarDate": source_date}
    with pytest.raises(AirflowException, match="Sleep calendarDate must be a valid YYYY-MM-DD"):
        sleep_task.prepare_parameters(payload, json.dumps(payload))


def test_sleep_validates_the_resolved_processing_date(sleep_task):
    sleep_task.processing_date = "20261109"
    payload = {"userProfilePK": 12, "calendarDate": "2026-11-09"}
    with pytest.raises(AirflowException, match="Resolved processing date"):
        sleep_task.prepare_parameters(payload, json.dumps(payload))


@pytest.mark.parametrize("extra_fields", [
    {},
    {"deepSleepSeconds": None, "remSleepSeconds": None},
    {"napTimeSeconds": 900, "sleepScores": {"overall": {"value": None}}},
])
def test_null_keys_use_same_run_summary_and_processing_date(sleep_task, no_data_payload, extra_fields):
    archive = Path(sleep_task.json_file)
    raw_json = (json.dumps({**no_data_payload, **extra_fields}, indent=2) + "\r\n").encode()
    archive.write_bytes(raw_json)
    (archive.parent / "_SUCCESS").touch()
    summary = Path(sleep_task.summary_json_file)
    summary.write_text('{"userProfileId":12,"calendarDate":"2026-11-09"}', encoding="utf-8")
    (summary.parent / "_SUCCESS").touch()

    with patch.object(loader_module, "PostgresHook") as hook:
        sleep_task.execute({})
    hook.return_value.run.assert_called_once()
    call = hook.return_value.run.call_args.kwargs
    assert call["parameters"] == (12, date(2026, 11, 9), raw_json.decode())
    assert call["autocommit"] is False
    assert archive.read_bytes() == raw_json


def test_null_calendar_date_uses_processing_date_without_summary(sleep_task):
    raw_json = '{"userProfilePK":12,"calendarDate":null}'
    assert sleep_task.prepare_parameters(json.loads(raw_json), raw_json) == (
        12, date(2026, 11, 9), raw_json
    )


@pytest.mark.parametrize("summary_json, complete, error", [
    ('{"userProfileId":12,"calendarDate":"2026-11-09"}', False, "_SUCCESS"),
    ('{"userProfileId":12,"calendarDate":"2026-11-08"}', True, "does not match"),
    ('{"userProfileId":12}', True, "Daily Summary calendarDate"),
    ('{"userProfileId":null,"calendarDate":"2026-11-09"}', True, "Daily Summary userProfileId"),
    ('{"userProfileId":false,"calendarDate":"2026-11-09"}', True, "Daily Summary userProfileId"),
    ('{"userProfileId":', True, "not valid JSON"),
])
def test_null_profile_requires_valid_same_date_summary(
    sleep_task, no_data_payload, summary_json, complete, error
):
    archive = Path(sleep_task.json_file)
    archive.write_text(json.dumps(no_data_payload), encoding="utf-8")
    (archive.parent / "_SUCCESS").touch()
    summary = Path(sleep_task.summary_json_file)
    summary.write_text(summary_json, encoding="utf-8")
    if complete:
        (summary.parent / "_SUCCESS").touch()
    with patch.object(loader_module, "PostgresHook") as hook:
        with pytest.raises(AirflowException, match=error):
            sleep_task.execute({})
    hook.assert_not_called()


@pytest.mark.parametrize("raw_json, complete, error", [
    ('{"id":100,"calendarDate":"2026-11-09"}', True, "userProfilePK"),
    ('{"userProfilePK":12}', True, "calendarDate"),
    ('{"userProfilePK":12,"calendarDate":"2026-11-08"}', True, "does not match"),
    ('{"userProfilePK":12,"calendarDate":"2026-11-09"}', False, "_SUCCESS"),
    ('{"userProfilePK":12,', True, "not valid JSON"),
    ("[]", True, "must be an object"),
])
def test_invalid_sleep_archive_is_rejected_before_database(
    sleep_task, raw_json, complete, error
):
    archive = Path(sleep_task.json_file)
    archive.write_text(raw_json, encoding="utf-8")
    if complete:
        (archive.parent / "_SUCCESS").touch()
    with patch.object(loader_module, "PostgresHook") as hook:
        with pytest.raises(AirflowException, match=error):
            sleep_task.execute({})
    hook.assert_not_called()
    assert archive.read_text(encoding="utf-8") == raw_json


def test_sleep_binds_original_json_and_uses_packaged_upsert(sleep_task):
    archive = Path(sleep_task.json_file)
    raw_json = (
        '{"id":100,"userProfilePK":9223372036854775807,"calendarDate":"2026-11-09",'
        '"sleepScores":{"overall":{"value":80}},"napTimeSeconds":null,'
        '"unknownGarminField":[true,0.12345678901234567890123456789]}\r\n'
    )
    archive.write_bytes(raw_json.encode("utf-8"))
    (archive.parent / "_SUCCESS").touch()
    with patch.object(loader_module, "PostgresHook") as hook:
        sleep_task.execute({})
    hook.assert_called_once_with(postgres_conn_id="synthetic_loader", log_sql=False)
    run = hook.return_value.run
    run.assert_called_once()
    call = run.call_args.kwargs
    assert "INSERT INTO staging.stg_garmin_sleep" in call["sql"]
    assert "ON CONFLICT (user_profile_id, calendar_date)" in call["sql"]
    assert "DO UPDATE SET payload = EXCLUDED.payload" in call["sql"]
    assert call["sql"].count("%s") == 3
    assert call["parameters"] == (2**63 - 1, date(2026, 11, 9), raw_json)
    assert call["autocommit"] is False
    assert archive.read_bytes() == raw_json.encode("utf-8")
