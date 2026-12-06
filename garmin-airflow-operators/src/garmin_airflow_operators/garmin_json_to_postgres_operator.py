"""Transactional PostgreSQL loading for checked Garmin JSON files."""

from __future__ import annotations

import json
import re
from datetime import date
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


def parse_calendar_date(value: object, field: str) -> date:
    try:
        parsed = date.fromisoformat(value) if isinstance(value, str) else None
        if parsed is None or parsed.isoformat() != value:
            raise ValueError
    except ValueError:
        raise AirflowException(f"{field} must be a valid YYYY-MM-DD date") from None
    return parsed


class GarminJsonToPostgresOperator(SQLExecuteQueryOperator):
    """Load JSON from the file validated by the upstream Check task.

    Callers supply a SQL resource and subclasses implement ``prepare_parameters``.
    SQL paths are relative to ``sql_package``. In SQL resources,
    ``{qualified_table}`` expands to the quoted schema and table identifiers.
    """

    template_fields = (*SQLExecuteQueryOperator.template_fields, "json_file", "processing_date")
    # Packaged SQL is loaded at execution time. An archive path ending in .json is a value.
    template_ext = ()
    sql_package = "garmin_airflow_operators"

    def __init__(
        self,
        *,
        json_file: str | XComArg,
        processing_date: str,
        postgres_conn_id: str,
        schema_name: str,
        table_name: str,
        sql_resource: str,
        **kwargs: object,
    ) -> None:
        self.json_file = json_file
        self.processing_date = processing_date
        self.schema_name = schema_name
        self.table_name = table_name
        schema = quote_identifier(schema_name, "schema_name")
        table = quote_identifier(table_name, "table_name")
        self.qualified_table = f"{schema}.{table}"
        self.sql_resource = sql_resource
        kwargs["do_xcom_push"] = False
        super().__init__(
            sql="", conn_id=postgres_conn_id, autocommit=False,
            hook_params={"log_sql": False}, **kwargs,
        )

    def prepare_parameters(self, payload: dict, raw_json: str) -> tuple:
        """Validate payload-specific fields and return SQL bind parameters."""
        raise NotImplementedError("Garmin loaders must implement prepare_parameters")

    def execute(self, context: Context) -> None:
        raw_json = Path(self.json_file).read_bytes().decode("utf-8")
        self.parameters = self.prepare_parameters(json.loads(raw_json), raw_json)
        try:
            sql = resources.files(self.sql_package).joinpath(self.sql_resource).read_text(encoding="utf-8")
        except (OSError, UnicodeError, ModuleNotFoundError):
            raise AirflowException(f"Cannot read packaged SQL resource: {self.sql_resource}") from None
        self.sql = sql.replace("{qualified_table}", self.qualified_table)
        super().execute(context)
