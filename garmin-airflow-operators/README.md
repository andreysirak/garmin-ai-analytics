# Garmin Airflow operators

A standalone Python project for loading immutable JSON archives into PostgreSQL.
Ingestion remains in `garmin-integration/garmin-data-ingestion/python`.

The DAG uses `GarminJsonToPostgresOperator` for Sleep and Daily Summary V2.
Each task supplies a packaged UPSERT using the standard Airflow `sql`, `conn_id`,
and `parameters` arguments. Setup and Load receive the same fixed `schema_name`
and `table_name` task params, which the SQL templates validate and quote.

Ingestion publishes the archive path. Check validates the file, its empty
`_SUCCESS` marker, and source-specific availability and integrity rules. It
returns a SHA-256 digest through XCom. Load reads the same path and binds the
original UTF-8 JSON as `payload`, preserving whitespace and numeric precision.
The UPSERT verifies the digest before using the JSONB and derives its database
keys from the payload. Load XCom output and SQL parameter logging are disabled.
See the [staging documentation](../docs/postgresql.md#staging-setup-and-loading)
for existing-table behavior.

Use the constrained environment in [CONTRIBUTING.md](../CONTRIBUTING.md), including
`pip install -e 'garmin-airflow-operators[dev]'`. Unit/static checks from repo root:

```bash
pytest -q garmin-airflow-operators/tests airflow/tests/test_daily_summary_loader.py
ruff check garmin-airflow-operators airflow/dags airflow/tests
```

Tests use temporary archives and mock XCom and SQL execution. The Airflow Dockerfile
copies the package, including its SQL directory, into the existing Python path.
Rebuild/load the Airflow image after changes; source-only DAG updates do not
install the new package in an existing deployment.
