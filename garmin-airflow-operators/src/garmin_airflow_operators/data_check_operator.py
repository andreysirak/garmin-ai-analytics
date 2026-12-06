"""Archive completion and availability checks for Garmin ingestion."""

from __future__ import annotations

import json
from datetime import date
from hashlib import sha256
from pathlib import Path
from uuid import UUID

from airflow.exceptions import AirflowException
from airflow.sdk import BaseOperator, Context, XComArg


def parse_calendar_date(value: object, field: str) -> date:
    try:
        parsed = date.fromisoformat(value) if isinstance(value, str) else None
        if parsed is None or parsed.isoformat() != value:
            raise ValueError
    except ValueError:
        raise AirflowException(f"{field} must be a valid YYYY-MM-DD date") from None
    return parsed


def _reject_json_constant(value: str) -> None:
    raise ValueError("Non-standard JSON constant")


def read_json_archive(json_file: object) -> tuple[dict, str]:
    """Validate a completed archive and return the object and digest of its bytes."""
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
        raw_json = archive.read_bytes()
        text = raw_json.decode("utf-8")
    except UnicodeError:
        raise AirflowException("Archive is not valid UTF-8 JSON") from None
    except OSError as error:
        raise AirflowException(f"Cannot read JSON archive: {error.strerror}") from None
    except (RuntimeError, ValueError):
        raise AirflowException("Cannot resolve JSON archive directory or files") from None
    try:
        payload = json.loads(text, parse_constant=_reject_json_constant)
    except ValueError:
        raise AirflowException("Archive is not valid JSON") from None
    if not isinstance(payload, dict):
        raise AirflowException("Archive JSON must be an object")
    return payload, sha256(raw_json).hexdigest()


class GarminDataCheckOperator(BaseOperator):
    """Validate the current archive and delegate the availability check."""

    template_fields = ("json_file", "processing_date")

    def __init__(self, *, json_file: str | XComArg, processing_date: str, **kwargs: object) -> None:
        self.json_file = json_file
        self.processing_date = processing_date
        super().__init__(**kwargs)

    def execute(self, context: Context) -> str:
        payload, digest = read_json_archive(self.json_file)
        self.check_availability(payload)
        return digest

    def check_availability(self, payload: dict) -> None:
        raise NotImplementedError


class GarminDailySummaryV2CheckOperator(GarminDataCheckOperator):
    """Require V2 records with valid identifiers and unique profile-date keys."""

    def check_availability(self, payload: dict) -> None:
        records = payload.get("data")
        if not isinstance(records, list) or not records:
            raise AirflowException("Daily Summary V2: no data available")

        expected_date = parse_calendar_date(self.processing_date, "Resolved processing date")
        seen_keys: set[tuple[int, date]] = set()
        for index, record in enumerate(records):
            field = f"Daily Summary V2 data[{index}]"
            if not isinstance(record, dict):
                raise AirflowException(f"{field} must be an object")
            profile_id = record.get("userProfilePk")
            if type(profile_id) is not int or not 0 < profile_id <= 9223372036854775807:
                raise AirflowException(f"{field}.userProfilePk must be a positive bigint integer")
            calendar_date = parse_calendar_date(record.get("calendarDate"), f"{field}.calendarDate")
            if calendar_date != expected_date:
                raise AirflowException(
                    f"{field}.calendarDate {calendar_date} "
                    f"does not match resolved processing date {expected_date}"
                )
            uuid = record.get("uuid")
            try:
                if not isinstance(uuid, str) or str(UUID(uuid)) != uuid.lower():
                    raise ValueError
            except ValueError:
                raise AirflowException(f"{field}.uuid must be a hyphenated UUID string") from None

            key = (profile_id, calendar_date)
            if key in seen_keys:
                raise AirflowException(f"{field} has a duplicate userProfilePk/calendarDate key")
            seen_keys.add(key)


class GarminSleepCheckOperator(GarminDataCheckOperator):
    """Require a Sleep ID, a valid profile ID, and a matching date when provided."""

    def check_availability(self, payload: dict) -> None:
        if payload.get("id") is None:
            raise AirflowException("Sleep: no data available")
        profile_id = payload.get("userProfilePK")
        if profile_id is None:
            raise AirflowException("Sleep: userProfilePK is missing")
        if type(profile_id) is not int or not 0 < profile_id <= 2**63 - 1:
            raise AirflowException("Sleep: userProfilePK must be a positive bigint integer")

        expected_date = parse_calendar_date(self.processing_date, "Resolved processing date")
        if "calendarDate" in payload and payload["calendarDate"] is None:
            calendar_date = expected_date
        else:
            calendar_date = parse_calendar_date(payload.get("calendarDate"), "Sleep calendarDate")
        if calendar_date != expected_date:
            raise AirflowException(
                f"Sleep calendarDate {calendar_date} "
                f"does not match resolved processing date {expected_date}"
            )
