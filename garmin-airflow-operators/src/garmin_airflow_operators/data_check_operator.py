"""Archive completion and availability checks for Garmin ingestion."""

from __future__ import annotations

import json
from pathlib import Path

from airflow.exceptions import AirflowException
from airflow.sdk import BaseOperator, Context, XComArg


def _reject_json_constant(value: str) -> None:
    raise ValueError("Non-standard JSON constant")


def read_json_archive(json_file: object) -> dict:
    """Validate a completed archive and return its JSON object."""
    if not isinstance(json_file, str) or not Path(json_file).is_absolute():
        raise AirflowException("json_file must be an absolute file path")
    try:
        file_path = Path(json_file)
        directory = file_path.parent.resolve()
        if not directory.is_dir():
            raise AirflowException("JSON file parent is not an existing archive directory")
        archive = file_path.resolve()
        marker = directory / "_SUCCESS"
        if any(not path.resolve().is_relative_to(directory) for path in (archive, marker)):
            raise AirflowException("JSON archive and marker must stay within the source directory")
        if not marker.is_file() or marker.stat().st_size != 0:
            raise AirflowException(f"JSON archive lacks an empty _SUCCESS marker: {directory}")
        raw_json = archive.read_bytes().decode("utf-8")
    except UnicodeError:
        raise AirflowException("Archive is not valid UTF-8 JSON") from None
    except OSError as error:
        raise AirflowException(f"Cannot read JSON archive: {error.strerror}") from None
    except (RuntimeError, ValueError):
        raise AirflowException("Cannot resolve JSON archive directory or files") from None
    try:
        payload = json.loads(raw_json, parse_constant=_reject_json_constant)
    except ValueError:
        raise AirflowException("Archive is not valid JSON") from None
    if not isinstance(payload, dict):
        raise AirflowException("Archive JSON must be an object")
    return payload


class GarminDataCheckOperator(BaseOperator):
    """Validate the current archive and delegate the availability check."""

    template_fields = ("json_file",)

    def __init__(self, *, json_file: str | XComArg, **kwargs: object) -> None:
        self.json_file = json_file
        super().__init__(**kwargs)

    def execute(self, context: Context) -> None:
        self.check_availability(read_json_archive(self.json_file))

    def check_availability(self, payload: dict) -> None:
        raise NotImplementedError


class GarminDailySummaryV2CheckOperator(GarminDataCheckOperator):
    """Require a non-empty V2 response array."""

    def check_availability(self, payload: dict) -> None:
        records = payload.get("data")
        if not isinstance(records, list) or not records:
            raise AirflowException("Daily Summary V2: no data available")


class GarminSleepCheckOperator(GarminDataCheckOperator):
    """Require a non-null Sleep ID and a valid profile ID."""

    def check_availability(self, payload: dict) -> None:
        if payload.get("id") is None:
            raise AirflowException("Sleep: no data available")
        profile_id = payload.get("userProfilePK")
        if profile_id is None:
            raise AirflowException("Sleep: userProfilePK is missing")
        if type(profile_id) is not int or not 0 < profile_id <= 2**63 - 1:
            raise AirflowException("Sleep: userProfilePK must be a positive bigint integer")
