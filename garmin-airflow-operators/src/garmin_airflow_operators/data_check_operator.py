"""Availability checks for Garmin ingestion archives."""

from __future__ import annotations

from airflow.exceptions import AirflowException
from airflow.sdk import BaseOperator, Context, XComArg

from garmin_airflow_operators.json_archive_load_operator import read_json_archive


class GarminDataCheckOperator(BaseOperator):
    """Read the current archive and delegate the availability check."""

    template_fields = ("json_file",)

    def __init__(self, *, json_file: str | XComArg, **kwargs: object) -> None:
        self.json_file = json_file
        super().__init__(**kwargs)

    def execute(self, context: Context) -> None:
        payload, _ = read_json_archive(self.json_file)
        self.check_availability(payload)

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
