"""Validate and stage Garmin Daily Summary V2 archive records."""

from __future__ import annotations

from datetime import date
from uuid import UUID

from airflow.exceptions import AirflowException
from airflow.sdk import XComArg

from garmin_airflow_operators.json_archive_load_operator import (
    JsonArchiveLoadOperator,
    parse_calendar_date,
)


class GarminDailySummaryV2LoadOperator(JsonArchiveLoadOperator):
    """Validate the entire response before binding it for a set-based upsert."""

    def __init__(
        self,
        *,
        json_file: str | XComArg,
        processing_date: str,
        postgres_conn_id: str,
        schema_name: str,
        table_name: str,
        **kwargs: object,
    ) -> None:
        super().__init__(
            json_file=json_file,
            processing_date=processing_date,
            postgres_conn_id=postgres_conn_id,
            schema_name=schema_name,
            table_name=table_name,
            sql_resource="sql/daily_summary_v2_upsert.sql",
            **kwargs,
        )

    def prepare_parameters(self, payload: dict, raw_json: str) -> tuple[str | XComArg, str]:
        expected_date = parse_calendar_date(self.processing_date, "Resolved processing date")
        records = payload.get("data")
        if not isinstance(records, list):
            raise AirflowException("Daily Summary V2 data must be an array")
        if not records:
            self.log.info("Daily Summary V2 data is empty for %s; staging zero rows", expected_date)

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

        # PostgreSQL extracts each object from the original JSON without Python reserialization.
        return self.json_file, raw_json
