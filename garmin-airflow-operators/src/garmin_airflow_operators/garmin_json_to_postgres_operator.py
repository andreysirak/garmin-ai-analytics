"""Transactional PostgreSQL loading for checked Garmin JSON files."""

from __future__ import annotations

import re
from importlib import resources
from pathlib import Path

from airflow.exceptions import AirflowException
from airflow.providers.common.sql.operators.sql import SQLExecuteQueryOperator
from airflow.sdk import Context, XComArg


def quote_identifier(value: str, parameter: str) -> str:
    """Quote a configured PostgreSQL identifier after validating its characters and length."""
    if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]{0,62}", value):
        raise ValueError(f"{parameter} must be a PostgreSQL identifier of up to 63 ASCII characters")
    return f'"{value}"'


class GarminJsonToPostgresOperator(SQLExecuteQueryOperator):
    """Bind the original JSON text to a packaged UPSERT."""

    template_fields = (*SQLExecuteQueryOperator.template_fields, "json_file")
    # Archive paths are values. The SQL resource is read explicitly.
    template_ext = ()

    def __init__(self, *, json_file: str | XComArg, sql: str, **kwargs: object) -> None:
        self.json_file = json_file
        try:
            statement = resources.files(__package__).joinpath(sql).read_text(encoding="utf-8")
        except (OSError, UnicodeError):
            raise AirflowException(f"Cannot read packaged SQL resource: {sql}") from None
        kwargs["do_xcom_push"] = False
        super().__init__(sql=statement, hook_params={"log_sql": False}, **kwargs)

    def execute(self, context: Context) -> None:
        raw_json = Path(self.json_file).read_bytes().decode("utf-8")
        self.parameters = {**(self.parameters or {}), "payload": raw_json}
        super().execute(context)
