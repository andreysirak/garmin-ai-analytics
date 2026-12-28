"""Load two synthetic readings into an isolated development database once."""

import os
import sys
from pathlib import Path

from configure_postgresql_roles import psql

DAG_SQL = Path(__file__).resolve().parents[2] / "airflow/dags/sql"


def sample_sql() -> str:
    # Render only the two fixed identifiers in the existing staging templates.
    statements = ["BEGIN;", """
        DO $$ BEGIN
            IF EXISTS (SELECT FROM pg_tables WHERE schemaname IN ('staging', 'chat')) THEN
                RAISE EXCEPTION 'Expected a fresh database';
            END IF;
        END $$;
    """]
    for dataset in ("daily_summary_v2", "sleep"):
        template = (DAG_SQL / f"ensure_{dataset}_staging.sql").read_text()
        statements.append(template.replace("{{ params.schema_name | quote_identifier('schema_name') }}", "staging")
                          .replace("{{ params.table_name | quote_identifier('table_name') }}", f"stg_garmin_{dataset}"))
    statements.append("""
        INSERT INTO staging.stg_garmin_daily_summary_v2 (user_profile_id, calendar_date, payload, source_archive)
        VALUES (1, '2026-11-15', '{"userProfilePk":1,"movement":{"steps":{"value":4137}}}', 'synthetic');
        INSERT INTO staging.stg_garmin_sleep (user_profile_id, calendar_date, payload)
        VALUES (1, '2026-11-15', '{"sleepTimeSeconds":28800}');
        COMMIT;
    """)
    return "\n".join(statements)


if __name__ == "__main__":
    result = psql(os.environ["KUBE_CONTEXT"], [], sample_sql())
    if result.returncode:
        sys.exit("Cannot seed sample data. Use a fresh, isolated analytics database with no staging or chat tables.")
    print("Loaded synthetic profile 1 for 2026-11-15")
