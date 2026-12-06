"""Validate V2 records before staging."""

import pytest
from airflow.exceptions import AirflowException
from garmin_airflow_operators import GarminDailySummaryV2CheckOperator


def check(archive):
    return GarminDailySummaryV2CheckOperator(
        task_id="check_v2", json_file=str(archive), processing_date="2026-11-09",
    ).execute({})


@pytest.mark.parametrize("contents, error", [
    (b'{"data":[null]}', r"data\[0\] must be an object"),
    (b'{"data":[[]]}', r"data\[0\] must be an object"),
])
def test_v2_rejects_non_object_upsert_records(write_summary_v2_archive, contents, error):
    archive = write_summary_v2_archive({"data": []})
    archive.write_bytes(contents)
    with pytest.raises(AirflowException, match=error):
        check(archive)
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
    write_summary_v2_archive, summary_v2_record, field, value, error
):
    invalid = {**summary_v2_record, "userProfilePk": 42, field: value}
    archive = write_summary_v2_archive({"data": [summary_v2_record, invalid]})
    with pytest.raises(AirflowException, match=rf"data\[1\].*{error}"):
        check(archive)


@pytest.mark.parametrize("field", ["userProfilePk", "calendarDate", "uuid"])
def test_v2_requires_record_identifiers(
    write_summary_v2_archive, summary_v2_record, field
):
    summary_v2_record.pop(field)
    archive = write_summary_v2_archive({"data": [summary_v2_record]})
    with pytest.raises(AirflowException, match=field):
        check(archive)


@pytest.mark.parametrize("duplicate_uuid", [
    "123e4567-e89b-12d3-a456-426655440000",
    "123e4567-e89b-12d3-a456-426655440001",
])
def test_v2_rejects_duplicate_business_keys_regardless_of_uuid(
    write_summary_v2_archive, summary_v2_record, duplicate_uuid
):
    duplicate = {**summary_v2_record, "uuid": duplicate_uuid}
    archive = write_summary_v2_archive({"data": [summary_v2_record, duplicate]})
    with pytest.raises(AirflowException, match="duplicate userProfilePk/calendarDate key"):
        check(archive)
