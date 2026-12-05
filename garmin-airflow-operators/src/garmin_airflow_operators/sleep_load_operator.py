"""Load Garmin daily sleep responses through the shared JSON archive loader."""

from __future__ import annotations

from datetime import date

from airflow.exceptions import AirflowException
from airflow.sdk import XComArg

from garmin_airflow_operators.json_archive_load_operator import (
    JsonArchiveLoadOperator,
    parse_calendar_date,
)


class GarminSleepLoadOperator(JsonArchiveLoadOperator):
    """Validate the daily Sleep profile/date key and bind the full original JSON."""

    def __init__(
        self,
        *,
        json_file: str | XComArg,
        processing_date: str,
        postgres_conn_id: str,
        **kwargs: object,
    ) -> None:
        super().__init__(
            json_file=json_file,
            processing_date=processing_date,
            postgres_conn_id=postgres_conn_id,
            sql_resource="sql/sleep_upsert.sql",
            **kwargs,
        )

    def prepare_parameters(self, payload: dict, raw_json: str) -> tuple[int, date, str]:
        expected_date = parse_calendar_date(self.processing_date, "Resolved processing date")
        profile_id = payload.get("userProfilePK")
        if type(profile_id) is not int or not 0 < profile_id <= 9223372036854775807:
            raise AirflowException("Sleep userProfilePK must be a positive bigint integer")
        calendar_date = parse_calendar_date(payload.get("calendarDate"), "Sleep calendarDate")
        if calendar_date != expected_date:
            raise AirflowException(
                f"Sleep calendarDate {calendar_date} "
                f"does not match resolved processing date {expected_date}"
            )
        return profile_id, calendar_date, raw_json
