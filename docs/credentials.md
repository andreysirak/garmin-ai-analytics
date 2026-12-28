# One local setup file

Use [Getting Started](getting-started.md#2-credentials) to create
`config/credentials.local.json`. For an existing installation, first recover the
working values using the table below.

No PostgreSQL password prompts or manually duplicated `config/connections.json`
passwords are required. The credentials file must remain a regular, non-symlink
file with mode **0600**; deployment rejects other permissions rather than silently
changing them. It is excluded from Git and Docker build contexts. Passwords are
preserved exactly, including punctuation/Unicode, and must be nonempty single-line
strings. Secret values never belong in shell arguments, logs, commits, or issues.

## Why this local workaround exists

Setup uses a private file, runtime workloads use Kubernetes Secrets, and Airflow
tasks use Connections. There is no external secrets service. Protect the file,
editor backups and database dumps. Coordinate rotations explicitly.

## Accounts and field mapping

These are the accounts configured by the checked-in
[Airflow Helm values](../infrastructure/helm/airflow/values.yaml),
[analytics Helm values](../infrastructure/helm/postgresql/values.yaml), and
[role setup](../infrastructure/postgresql/roles.sql):

| Local entry | PostgreSQL account / purpose | Existing source |
| --- | --- | --- |
| `airflow.database.postgres_password` | `postgres`, Airflow PostgreSQL administrator | `airflow/airflow-postgresql`, key `postgres-password` |
| `airflow.database.password` | `airflow`, metadata login for database `airflow` | `airflow/airflow-postgresql`, key `password` |
| `postgresql.garmin_analytics_password` | `garmin_analytics`, analytics bootstrap superuser | `garmin-analytics/garmin-postgresql`, key `password` |
| `postgresql.garmin_schema_manager_password` | `garmin_schema_manager`, schema setup | Previous private config / Airflow `garmin_analytics_schema` Connection |
| `postgresql.garmin_loader_password` | `garmin_loader`, staging reads/writes | Previous private config / Airflow `garmin_analytics_loader` Connection |
| `airflow.fernet_key` | Empty for fresh local setup; preserve the original value when encryption is already enabled | `airflow/airflow-fernet-key`, key `fernet-key` |
| `postgresql.garmin_chat_app_password` | `garmin_chat_app`, read staging and write sessions | `garmin-analytics/garmin-chat-database`, key `password` |
| `chat.profile_id` | Positive JSON integer for server-side selection | Same Secret, key `profile-id` |
| `garmin.api_key` | Garmin Personal API authentication | Existing private config / `garmin-auth/garmin-api-credentials`, key `api-key` |

Airflow enables its separate `postgres` administrator and `airflow` login, so their
passwords are separate fields even if an older bootstrap happened to give them
the same value. Analytics uses the official PostgreSQL image with bootstrap user
`garmin_analytics` and `enablePostgresUser: false`; there is no additional configured
analytics `postgres` account to invent a password for. `garmin_owner` is NOLOGIN
and requires no password.

### Fresh installation

Choose six database passwords, a profile and a real or synthetic API value as described in [Getting Started](getting-started.md). Leave the template's
Fernet setting empty:

```json
"fernet_key": ""
```

No encryption-key generation is required for this local setup. Bootstrap creates
the `airflow-fernet-key` Secret with an explicitly empty `fernet-key` value, which
the existing Helm configuration passes to Airflow. Airflow then stores connection
passwords, connection extras, and Variables **unencrypted** in its metadata
database. Protect database files and backups along with the private setup file.
This deliberate local simplification is unsuitable for a shared or production
deployment. See [Airflow's Fernet implementation](https://github.com/apache/airflow/blob/3.3.1/airflow-core/src/airflow/models/crypto.py).

Keep the empty string explicitly in the file; missing, null, whitespace-only, and
invalid nonempty values such as `"test"` are rejected. Existing encryption remains
supported: a nonempty value must be a URL-safe base64-encoded 32-byte key.

`make kuber` validates the complete file and Connection definitions before
preparing the cluster. It checks all configured Secrets before creating missing
ones. The Chat Secret also carries the fixed username `garmin_chat_app`.
`make postgres` uses the three analytics bootstrap, schema and loader passwords.
`make airflow` checks Airflow and Garmin credentials. `make chat` checks the
Chat Secret and profile against the local file and staging data.
Only the last two commands need a running analytics database.

### Existing cluster: adopt the values already in use

Do this **before** deleting/rebuilding the cluster. Copy the template only if the
local file does not already exist; otherwise extend the existing file in place,
preserving `garmin.api_key` and all working values.

1. Populate every entry using the existing sources in the table, not newly chosen
   passwords. Kubernetes `Secret.data` values are base64-encoded; decode exactly
   once in a private editor/Secret viewer. Do not print them into terminal logs.
2. If encryption is already enabled, copy the **original** Fernet key. Replacing
   it with an empty or newly generated key prevents decryption of existing Airflow
   Connections, even if the metadata files were preserved. The empty local default
   applies to new installations; it does not migrate existing encrypted values.
   For an existing unencrypted installation, keep `"fernet_key": ""`.
3. For the schema manager and loader, copy their existing passwords from the old
   private connection configuration or password manager. The current Airflow
   Connections are another source when decrypted by the current installation
   using its original Fernet setting. An older schema Connection may still be named
   `garmin_analytics_migrations`. PostgreSQL stores verifiers, not recoverable
   plaintext passwords; an unknown password needs a separately reviewed rotation.
4. Remove password fields from any Garmin entries in an optional
   `config/connections.json` after adopting their passwords. Keep nonsecret field
   overrides and unrelated custom entries. Managed passwords belong only in
   `credentials.local.json`; inline copies are rejected even when they match.
5. Check configuration without applying anything:

   ```bash
   python3 infrastructure/scripts/database_credentials.py validate --scope all
   python3 infrastructure/scripts/database_credentials.py check --scope all
   ```

The live check expects all Secrets to exist. For a missing Secret, verify the
original values before running `make kuber`. Conflicts name the local entry and Secret/key, never either value. Missing Secret
keys are also conflicts. `make kuber` creates absent Secrets through stdin and never
patches/replaces existing ones. The metadata connection URI is derived from the
Airflow login password with proper URL encoding. API/access errors abort rather
than being interpreted as an absent Secret.

Existing application-role passwords are authenticated through the analytics
Service before grants or password changes. The helper rejects passwordless/trust
authentication. Only roles with no password receive the configured value, using
native `psql \password` without a TTY: input and confirmation are supplied through
stdin, client-side encryption protects SQL/server logs, and prompts/output are
captured. A conflicting existing password is reported, never reset automatically.

## Connection definitions and private passwords

`config/connections.example.json` is the default source of connection IDs, type,
host, port, database, login, and descriptions. Both Garmin entries remain explicit
and contain no password fields. `credentials.local.json` supplies only their
actual passwords through this mapping:

| Airflow connection ID | Private password entry |
| --- | --- |
| `garmin_analytics_schema` | `postgresql.garmin_schema_manager_password` |
| `garmin_analytics_loader` | `postgresql.garmin_loader_password` |

After Airflow is ready, `make airflow` reads those definitions, resolves the
passwords, and registers both connections. Normal setup requires editing only
`credentials.local.json` for passwords, not copying a connection file.

An optional mode-0600 `config/connections.json` can override individual definition
fields or add unrelated connections. `AIRFLOW_CONNECTIONS_FILE` selects an
alternative override file. Omit the file or use an empty JSON object for no overrides. Partial
overrides keep unspecified default fields; both required Garmin IDs remain.
The resolved settings, port ranges, PostgreSQL type, and intended dedicated logins
are validated before import. Managed password fields in either definition file
are errors; move those values to the mapped private entries.

Import creates missing connections and preserves existing custom entries; it
does not delete entries omitted from the file. Existing managed connection
conflicts still fail without overwriting credentials or connection destinations.

```bash
make airflow-connections-import
```

This reuses `credentials.local.json`; it does not ask for passwords. Credential
transport to the scheduler is through stdin. The importer registers objects using
Airflow's connection model in one transaction. It creates no plaintext password
files, temporary JSON import files, or credential snapshots. With the empty local
Fernet setting, passwords are stored unencrypted in metadata. Existing encrypted
installations retain encryption with their original key.

## Rebuild and explicit rotation

Preserve this same local file with both host database directories. After explicit
cluster recreation, `make kuber` recreates missing Secrets from the same values.
The database stages reattach existing data. Role
passwords and Airflow connections continue to match. There are no
`db-secrets-export`/`db-secrets-restore` snapshots. Protect the local file with your
database backups; preserve the original Fernet key whenever encryption is enabled.

API/JWT session keys and the SimpleAuth UI password are generated only when their
Secrets are absent. They are not PostgreSQL logins or stored-data encryption keys;
they can change on a rebuild. Existing runtime Secrets are preserved in place.

Password rotation remains an explicit administrative task. The interactive
`postgresql-loader-password` and `postgresql-schema-manager-password` targets are
available for deliberate rotation, not normal setup. Coordinate a rotation with
the local file and the affected live Secret/Connection yourself; deployment will
report a mismatch instead of silently making credentials agree.
