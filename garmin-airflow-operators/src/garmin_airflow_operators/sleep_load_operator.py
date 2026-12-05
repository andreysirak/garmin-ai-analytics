"""Load Garmin daily sleep responses through the shared JSON archive loader."""

from __future__ import annotations

from datetime import date

from airflow.exceptions import AirflowException
from airflow.sdk import XComArg

from garmin_airflow_operators.json_archive_load_operator import (
    JsonArchiveLoadOperator,
    parse_calendar_date,
    read_json_archive,
)


class GarminSleepLoadOperator(JsonArchiveLoadOperator):
    """Validate the daily Sleep profile/date key and bind the full original JSON."""

    template_fields = (*JsonArchiveLoadOperator.template_fields, "summary_json_file")

    def __init__(
        self,
        *,
        json_file: str | XComArg,
        summary_json_file: str | XComArg,
        processing_date: str,
        postgres_conn_id: str,
        **kwargs: object,
    ) -> None:
        self.summary_json_file = summary_json_file
        super().__init__(
            json_file=json_file,
            processing_date=processing_date,
            postgres_conn_id=postgres_conn_id,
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

        if "userProfilePK" not in payload:
            raise AirflowException("Sleep userProfilePK is missing")
        profile_id = payload["userProfilePK"]
        if profile_id is None:
            profile_id = self._profile_id_from_summary(expected_date)
        elif type(profile_id) is not int or not 0 < profile_id <= 9223372036854775807:
            raise AirflowException("Sleep userProfilePK must be a positive bigint integer")
        return profile_id, calendar_date, raw_json

    def _profile_id_from_summary(self, expected_date: date) -> int:
        try:
            summary, _ = read_json_archive(self.summary_json_file)
        except AirflowException as error:
            raise AirflowException(
                f"Sleep userProfilePK is null and the same-run Daily Summary archive is unusable: "
                f"{error}"
            ) from error
        summary_date = parse_calendar_date(summary.get("calendarDate"), "Daily Summary calendarDate")
        if summary_date != expected_date:
            raise AirflowException(
                f"Daily Summary calendarDate {summary_date} "
                f"does not match resolved processing date {expected_date}"
            )
        profile_id = summary.get("userProfileId")
        if type(profile_id) is not int or not 0 < profile_id <= 9223372036854775807:
            raise AirflowException("Daily Summary userProfileId must be a positive bigint integer")
        return profile_id
