# Set up and run Garmin chat

Follow this guide after the [local PostgreSQL/Airflow setup](../../docs/getting-started.md)
and successful daily-summary and sleep loads. Run all commands from the repository root.
The application login, saved private credentials and Kubernetes Secret must agree
before running `make chat-up`.

[Chat overview](../README.md) · [Analytics reference](analytics-reference.md) · [Verification](testing.md)

## Configuration and prerequisites

Use the existing single-node `kind-garmin-ai-analytics` context, analytics
PostgreSQL with backfilled `staging.stg_garmin_daily_summary_v2` and
`staging.stg_garmin_sleep` data. kind's
`standard` storage class must be available. Install Docker, kind, Helm, kubectl
and Python. Docker builds provide Java 25 and Node; local Java/Node are needed
only for the [offline checks](testing.md#offline-verification).

The profile is **server-side configuration**, not question/model/client input.
In Kubernetes, `GARMIN_CHAT_PROFILE_ID` comes from key `profile-id` in
`garmin-chat-database`. It must be a positive profile ID present in staging.
Local backend development supplies that environment variable directly.

See the [configuration reference](configuration.md) for chart defaults, local
overrides, model/context settings and transport and proxy timeouts.

## Application login and schema

Review the [role setup](../sql/create-app.sql) and [schema initialization](../sql/001-chat.sql)
before deployment. Back up the database. After both staging tables exist, run as
the bootstrap administrator:

```sh
psql -X -h 127.0.0.1 -p 5432 -U garmin_analytics -d garmin_analytics -W \
  -f garmin-chat/sql/create-app.sql
```

The script initializes the schema. Set the application password separately
with `psql`'s interactive `\password garmin_chat_app`; do not store it in SQL.
It can be rerun without recreating existing objects. The administrator owns
the schema and tables; `garmin_chat_app` receives SELECT on the two staging
tables, DML on the required chat tables, and sequence usage. It has no chat
schema creation or staging write privileges. Verify that an existing role has
no extra privileges, memberships or ownership. The script refuses roles that
can create database/schema objects, temporary tables, or modify staging.
PostgreSQL commonly grants TEMPORARY to PUBLIC by default; an administrator
must review all database users and remove that PUBLIC grant, granting TEMPORARY
only to roles that need it, before the script will succeed. This is a shared
database permission change and is not performed automatically. Review other
PUBLIC grants and ownership as well. Homebrew libpq provides `psql` on macOS.
The initialization includes the PostgreSQL tables from Spring AI 2.1.0 and Spring
Session 4.2.0. Review upstream schema changes before upgrading either library.

For an existing unreleased local chat installation, stop the backend and back
up any conversations to retain. The initialization is not a schema migration:
if the existing chat schema differs from the current SQL, an administrator must
manually reinitialize the `chat` schema after backup (which removes its
conversations, browser sessions and obsolete conversation/submission tables).
The idempotent initialization script does not drop old tables by itself.
Remove obsolete reader/writer grants and roles only after checking other uses.
Configure the new role and replace the old Secret credentials before restarting.
No database or Secret is changed by this guide until its commands are run.

In the existing mode-0600 `config/credentials.local.json`, preserve all entries
and add `postgresql.garmin_chat_app_password` and a **positive JSON integer**
at `chat.profile_id`. These additional chat entries are not managed by the
existing infrastructure bootstrap helpers.

For a new installation, create the Secret through stdin, without printing or
committing its contents. Run from the repository root:

```sh
python3 - <<'PY' | kubectl --context kind-garmin-ai-analytics -n garmin-analytics create -f -
import json
import sys
sys.path.insert(0, "infrastructure/scripts")
from local_credentials import DEFAULT_FILE, load_private_json, value
credentials = load_private_json(DEFAULT_FILE)
password = value(credentials, "postgresql.garmin_chat_app_password")
profile = credentials.get("chat", {}).get("profile_id")
if type(profile) is not int or profile <= 0:
    raise SystemExit("Set chat.profile_id to the selected positive profile ID")
print(json.dumps({
    "apiVersion": "v1", "kind": "Secret",
    "metadata": {"name": "garmin-chat-database", "namespace": "garmin-analytics"},
    "type": "Opaque",
    "stringData": {"username": "garmin_chat_app", "password": password,
                   "profile-id": str(profile)}
}))
PY
```

`create` fails rather than replacing an existing Secret. For an **existing chat
installation**, replace the username, password and profile before redeploying.
Remove obsolete writer keys after verifying they are unused.

```sh
python3 - <<'PY' | kubectl --context kind-garmin-ai-analytics -n garmin-analytics \
  patch secret garmin-chat-database --type merge --patch-file=/dev/stdin
import json
import sys
sys.path.insert(0, "infrastructure/scripts")
from local_credentials import DEFAULT_FILE, load_private_json, value
credentials = load_private_json(DEFAULT_FILE)
password = value(credentials, "postgresql.garmin_chat_app_password")
profile = credentials.get("chat", {}).get("profile_id")
if type(profile) is not int or profile <= 0:
    raise SystemExit("Set chat.profile_id to the selected positive profile ID")
print(json.dumps({"stringData": {"profile-id": str(profile),
                                "username": "garmin_chat_app",
                                "password": password},
                  "data": {"writer-username": None, "writer-password": None}}))
PY
```

Helm injects the credentials and `profile-id` using `secretKeyRef`, without
storing their values in the release. Custom Secret/key names are configurable
through the [database chart settings](configuration.md).
The internal database URL defaults to
`garmin-postgresql.garmin-analytics.svc.cluster.local:5432/garmin_analytics`.
Preserve the original working credentials when rebuilding the cluster. Updating
a database password also requires updating its Secret and restarting the backend.

## Deploy and open (for human review)

```sh
make chat-up
# Optional: make chat-up CHAT_VALUES=/private/path/chat-values.yaml
```

This lints values, builds/loads React and Spring Boot images into the existing
kind cluster, upgrades/installs the Helm chart, and waits for workloads and the
model-pull Job (timeout 30 minutes). A build ID restarts app Pods to pick up newly
loaded local images. After success, it starts frontend port-forwarding in the
same terminal. Open the address on the `Forwarding from` line. It normally uses
**http://127.0.0.1:5173** and uses a free port if the default is occupied. Set
`CHAT_PORT` to require a specific port. Keep the terminal open. Ctrl+C stops
forwarding while Pods keep running.

```sh
make chat-ui  # Reconnect later without rebuilding or redeploying.
# Optional: make chat-ui CHAT_PORT=5174
```

The ordinary setup Job runs per Helm revision and pulls a model only if missing.
It reaches Ollama through its Service, so downloads are written by the server
into the model PVC. Failed pulls fail the Job and `chat-up`; correct the cause
and rerun to create a fresh Job. Pod restarts reuse the model files. The PVC is
retained on Helm uninstall, but kind's node-local storage does not survive
cluster deletion. Existing host-backed PostgreSQL storage remains unchanged.

Inspect readiness and initialization:

```sh
kubectl --context kind-garmin-ai-analytics -n garmin-analytics \
  get deployments,pods,jobs,pvc -l app.kubernetes.io/instance=garmin-chat
kubectl --context kind-garmin-ai-analytics -n garmin-analytics \
  logs -l app.kubernetes.io/instance=garmin-chat,app.kubernetes.io/component=model-pull \
  --all-containers=true --prefix --tail=50
```

The backend exposes `/actuator/health/ollamaModel` via its internal Service
(port-forward backend 8081 for direct inspection). It reports available when
Ollama can inspect the selected model and the metadata does not explicitly
rule out text generation. Missing capability metadata leaves compatibility
unknown. The endpoint runs no inference. An unavailable or incompatible model
yields HTTP 503 with `Retry-After: 10` and a safe reason. See
[model readiness](configuration.md#model-readiness) for the live schema check.
Database failures have a separate safe error. Kubernetes probes keep the backend able to explain model
unavailability; Ollama server readiness permits setup before a model exists.
An `Insufficient cpu` event means a scheduling reservation problem, not an
active download. Interrupt an unsuccessful wait, fix resources and rerun
`chat-up`; a cluster rebuild is not required.
