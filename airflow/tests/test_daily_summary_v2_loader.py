"""Validate V2 archives through the loader without contacting PostgreSQL."""

from unittest.mock import patch

import pytest
from airflow.exceptions import AirflowException
from garmin_airflow_operators import GarminDailySummaryV2LoadOperator
from garmin_airflow_operators import json_archive_load_operator as loader_module


@pytest.fixture
def run_load():
    with patch.object(loader_module, "PostgresHook") as hook:
        def run(archive, date="2026-11-09"):
            return GarminDailySummaryV2LoadOperator(
                task_id="load_v2", json_file=str(archive), processing_date=date,
                postgres_conn_id="garmin_analytics_loader",
                schema_name="TestStaging", table_name="select",
            ).execute({})

        yield run, hook


@pytest.mark.parametrize("count", [0, 1, 2])
def test_v2_binds_the_original_response(
    run_load, write_summary_v2_archive, summary_v2_record, count
):
    load, hook = run_load
    second = {**summary_v2_record, "userProfilePk": 42,
              "uuid": "123e4567-e89b-12d3-a456-426655440001"}
    archive = write_summary_v2_archive({
        "data": [summary_v2_record, second][:count],
        "unknownEnvelopeField": {"nullable": None},
    })
    original = archive.read_bytes()

    assert load(archive) is None

    hook.assert_called_once_with(postgres_conn_id="garmin_analytics_loader", log_sql=False)
    hook.return_value.run.assert_called_once()
    arguments = hook.return_value.run.call_args.kwargs
    assert arguments["parameters"] == (str(archive), original.decode("utf-8"))
    assert arguments["autocommit"] is False
    assert 'INSERT INTO "TestStaging"."select" AS target' in arguments["sql"]
    assert archive.read_bytes() == original


@pytest.mark.parametrize("contents, error", [
    (b'{"data":', "not valid JSON"),
    (b"[]", "must be an object"),
    (b"{}", "data must be an array"),
    (b'{"data":null}', "data must be an array"),
    (b'{"data":{}}', "data must be an array"),
    (b'{"data":"[]"}', "data must be an array"),
    (b'{"data":[null]}', r"data\[0\] must be an object"),
    (b'{"data":[[]]}', r"data\[0\] must be an object"),
])
def test_v2_rejects_invalid_response_shape(run_load, write_summary_v2_archive, contents, error):
    load, hook = run_load
    archive = write_summary_v2_archive({"data": []})
    archive.write_bytes(contents)
    with pytest.raises(AirflowException, match=error):
        load(archive)
    hook.assert_not_called()
    assert archive.read_bytes() == contents


@pytest.mark.parametrize("field, value, error", [
    ("userProfilePk", None, "userProfilePk"),
    ("userProfilePk", True, "userProfilePk"),
    ("userProfilePk", "6201083", "userProfilePk"),
    ("userProfilePk", 6201083.0, "userProfilePk"),
    ("userProfilePk", 0, "userProfilePk"),
    ("userProfilePk", -1, "userProfilePk"),
    ("userProfilePk", 2**63, "userProfilePk"),
    ("calendarDate", None, "calendarDate must be a valid"),
    ("calendarDate", "20261109", "calendarDate must be a valid"),
    ("calendarDate", "2026-02-30", "calendarDate must be a valid"),
    ("calendarDate", "2026-11-10", "does not match resolved processing date"),
    ("uuid", None, "uuid must be a hyphenated UUID"),
    ("uuid", 123, "uuid must be a hyphenated UUID"),
    ("uuid", "123e4567e89b12d3a456426655440000", "uuid must be a hyphenated UUID"),
    ("uuid", "not-a-uuid", "uuid must be a hyphenated UUID"),
])
def test_v2_validates_keys_on_all_records(
    run_load, write_summary_v2_archive, summary_v2_record, field, value, error
):
    load, hook = run_load
    invalid = {**summary_v2_record, "userProfilePk": 42, field: value}
    archive = write_summary_v2_archive({"data": [summary_v2_record, invalid]})
    with pytest.raises(AirflowException, match=rf"data\[1\].*{error}"):
        load(archive)
    hook.assert_not_called()


@pytest.mark.parametrize("field", ["userProfilePk", "calendarDate", "uuid"])
def test_v2_requires_record_identifiers(
    run_load, write_summary_v2_archive, summary_v2_record, field
):
    load, hook = run_load
    summary_v2_record.pop(field)
    archive = write_summary_v2_archive({"data": [summary_v2_record]})
    with pytest.raises(AirflowException, match=field):
        load(archive)
    hook.assert_not_called()


def test_v2_rejects_invalid_processing_date_for_empty_data(run_load, write_summary_v2_archive):
    load, hook = run_load
    archive = write_summary_v2_archive({"data": []})
    with pytest.raises(AirflowException, match="Resolved processing date"):
        load(archive, date="2026-11-31")
    hook.assert_not_called()


@pytest.mark.parametrize("duplicate_uuid", [
    "123e4567-e89b-12d3-a456-426655440000",
    "123e4567-e89b-12d3-a456-426655440001",
])
def test_v2_rejects_duplicate_business_keys_regardless_of_uuid(
    run_load, write_summary_v2_archive, summary_v2_record, duplicate_uuid
):
    load, hook = run_load
    duplicate = {**summary_v2_record, "uuid": duplicate_uuid}
    archive = write_summary_v2_archive({"data": [summary_v2_record, duplicate]})
    with pytest.raises(AirflowException, match="duplicate userProfilePk/calendarDate key"):
        load(archive)
    hook.assert_not_called()


def test_v2_requires_a_completed_archive(run_load, write_summary_v2_archive):
    load, hook = run_load
    archive = write_summary_v2_archive({"data": []})
    (archive.parent / "_SUCCESS").unlink()
    with pytest.raises(AirflowException, match="_SUCCESS"):
        load(archive)
    hook.assert_not_called()
