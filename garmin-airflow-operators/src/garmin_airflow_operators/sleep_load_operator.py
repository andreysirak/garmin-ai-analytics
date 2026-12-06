"""Load Garmin daily sleep responses through the shared JSON archive loader."""

from __future__ import annotations

from datetime import date

from airflow.exceptions import AirflowException
from airflow.sdk import XComArg

from garmin_airflow_operators.garmin_json_to_postgres_operator import (
    GarminJsonToPostgresOperator,
    parse_calendar_date,
)


class GarminSleepLoadOperator(GarminJsonToPostgresOperator):
    """Validate the Sleep date and bind the staging key and original JSON."""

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
            sql_resource="sql/sleep_upsert.sql",
            **kwargs,
        )

    def prepare_parameters(self, payload: dict, raw_json: str) -> tuple[int, date, str]:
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

        return payload["userProfilePK"], calendar_date, raw_json
