# Getting started

Run commands from the repository root, one at a time. Use `make help` for the
command list. For a first run without a Garmin account, use the **synthetic**
choices below. For an existing installation, keep your original credentials,
database directories and Docker context. [Migrate older node-local databases](database-storage.md#one-time-migration-from-node-local-pvcs)
before changing storage.

## 1. Prerequisites

Use a non-root account, Git, GNU Make, Docker, kind, kubectl (with Kustomize),
Helm, Python 3.10+ and the PostgreSQL client (`psql`). On macOS, install the
Command Line Tools for Git and Make. For a new Colima setup:

```sh
brew install colima docker docker-buildx kind kubectl helm python libpq
colima start --cpu 4 --memory 8
docker context show
docker info --format 'CPUs={{.NCPU}} RAM(bytes)={{.MemTotal}}'
docker buildx version
python3 --version
```

Docker Desktop can supply Docker and Buildx instead. If Homebrew Buildx is missing from the Docker CLI, follow the plugin directory
instructions in `brew info docker-buildx`. Make finds Homebrew libpq
even when it is off PATH. Use a writable checkout under your home directory
shared with the VM. Free loopback ports **5432** and **8080** before creating
kind, even if you skip Airflow. Allow space and network access for images,
charts and the first model download. Docker builds supply Java and Node.

Four VM CPUs and 8 GiB RAM are a starting point. The
[earlier capacity check](verification/0076-local-capacity-reference.md) covered a
different workload. Check actual resources in section 6 before running concurrent
jobs. For an existing VM, follow the [resize guide](local-operations.md).

## 2. Credentials

For a **new checkout only**, create the ignored private file without replacing
an existing one:

```sh
(umask 077 && cp -n config/credentials.example.json config/credentials.local.json)
chmod 600 config/credentials.local.json
```

Edit the JSON privately. Keep every section, even when skipping Airflow.
For an existing cluster, [adopt the working values](credentials.md#existing-cluster-adopt-the-values-already-in-use)
before running Make. Never commit credentials, raw Garmin data or database dumps.

- Set all **six passwords** to distinct, nonempty single-line strings. The four
  `postgresql` entries cover the analytics administrator, schema manager, loader
  and Chat login. The two `airflow.database` entries belong to Airflow's own server.
- Set `chat.profile_id` to a positive integer **without quotes**. Use `1` for
  synthetic data or your Garmin profile ID for ingestion.
- Set `garmin.api_key` to `synthetic-local-only` for offline development, or your
  own Personal API key for live ingestion. Keep the Garmin pipeline paused when
  using synthetic data.
- For a fresh local setup keep `"fernet_key": ""`. Airflow then stores Connection
  passwords and Variables unencrypted in its metadata database. Preserve the
  original key if encryption is already enabled.

The **local file** supplies setup and recovery values. **Kubernetes Secrets**
deliver them to workloads. **Airflow Connections** tell tasks how to log into
analytics PostgreSQL. Make derives those from `config/connections.example.json`
and the private passwords. No external Secret Manager or second password file
is needed. Back up the private file securely.

## 3. Bootstrap

Each command checks its prerequisites. **Pause before the last command on a
new database** to load data as described below. Run these stages separately:

```sh
make kuber
make postgres
make airflow
make chat
```

On a fresh synthetic database,
run `make chat-sample-data` once after `make postgres` (see section 8). For
live ingestion, open Airflow as in section 5, trigger `garmin_daily_pipeline`
for a date with readings and wait for the sleep and daily-summary loads.
Skip this step if the profile already has staging data.

| Command | What it does |
| --- | --- |
| `make kuber` | Checks configuration and storage, creates or reuses the local kind cluster and prepares namespaces and missing Secrets. It checks the profile's format only and deploys no applications. |
| `make postgres` | Deploys analytics PostgreSQL, applies roles and grants, initializes unset passwords and verifies authenticated access on `127.0.0.1:5432`. This database holds Garmin readings and Chat sessions. |
| `make airflow` | Builds and loads ingestion, auth and Airflow images, deploys Airflow with a separate PostgreSQL server for DAG history and Connections, then imports missing Connections. It leaves existing entries intact. |
| `make chat` | Checks both staging tables and looks for the configured profile in either one. It prepares the Chat login and session tables, builds and loads the apps, then waits for Ollama, model setup, Spring Boot and React. |

`make chat` prepares only the [standard database and Secret](../garmin-chat/docs/configuration.md#database-settings).
It checks the merged Helm values before contacting PostgreSQL. Model, context
and resource overrides still work. For a different database URL, Secret name
or key names, use [manual Helm deployment](../garmin-chat/docs/setup.md#manual-helm-deployment)
instead of `make chat`.

Rerun just the relevant stage after changes. Deployments can replace their own
Pods. Conflicting Secrets and existing login passwords stop setup. Keep the
working credentials and investigate discrepancies before retrying.

## 4. Optional Airflow

Chat reads analytics PostgreSQL directly. On a populated database, the entire
Chat path is:

```sh
make kuber
make postgres
make chat
```

On a blank development database, insert the [sample data](#8-contributor-development)
between the last two commands. Airflow namespaces and Secrets alone do not run
Airflow, its metadata server or any ingestion jobs.

## 5. Access the applications

- **Chat** — run `make chat-ui` in a separate terminal. Open the address on
  the `Forwarding from` line, usually **http://127.0.0.1:5173**. Keep that
  terminal open. Ctrl+C ends forwarding while the Pods keep running. Chat uses
  a browser session cookie, so there is no Chat UI password to retrieve.
- **Airflow** — `make airflow-ui` prints **http://localhost:8080** and tries
  to open it. Sign in as `admin` using `make airflow-password` in a private
  terminal. The kind port mapping works without a port-forward.
- **Analytics** — connect a PostgreSQL client to `127.0.0.1:5432`, database
  `garmin_analytics`, with the appropriate [database login](postgresql.md).
  To display the existing `garmin_analytics` administrator password, run
  `make postgresql-password` in a private terminal. The metadata server,
  backend and Ollama use internal Services.

The two password commands under **ACCESS** in `make help` only read existing
Secrets. Keep their output out of logs. The **MAINTENANCE** commands
`make postgresql-loader-password` and `make postgresql-schema-manager-password`
**rotate** those logins interactively. Use them only for
[planned credential changes](credentials.md#rebuild-and-explicit-rotation).

## 6. System status and diagnostics

```sh
make cluster-status      # kind node and readiness
make infra-status        # namespaces, Helm releases and Pods
make postgresql-status   # analytics release history, Service and volume
make infra-resources     # capacity, requests, limits and available live usage
make infra-validate      # render Kustomize and Helm without deploying
kubectl --context kind-garmin-ai-analytics get events -A --sort-by=.lastTimestamp
```

Look for Ready Pods and completed setup Jobs. Live usage needs Metrics Server.
Compare requests with allocatable resources for scheduling. A memory limit
can still be reached after a Pod starts.

## 7. Restart and destroy

Finish active jobs first. Restarts require deployed workloads, wait for rollouts
and reuse images, credentials and volumes.

| Command | Effect |
| --- | --- |
| `make restart-chat` | Restarts backend and frontend only. Ollama stays up. Reconnect with `make chat-ui`. |
| `make restart-airflow` | Restarts scheduler, API server and DAG processor. Both databases stay up. |
| `make restart-postgres` | Interrupts analytics connections briefly and tests the login after recovery. Clients may need to reconnect. |
| `make destroy` | Checks storage and asks you to type the cluster name. Deletes the entire local kind cluster, including any other workloads in it. |

Before destruction, [back up and stop writers and databases](database-storage.md#explicit-rebuild-after-migration-55).
Keep the same checkout, account and Docker environment.

- **Kept on the host** — `data/postgresql/garmin-analytics` (including Chat
  history and sessions), `data/postgresql/airflow` (DAG history and Connections),
  `data/raw/garmin`, `airflow/dags` and `config/credentials.local.json`.
- **Deleted with kind** — namespaces, Secrets, releases, Pods, Jobs, volume
  objects and node-local files including Airflow task logs and Ollama models.
  Repeat the relevant bootstrap stages to reattach host data, recreate Secrets,
  reload images and download the model again. The generated Airflow UI password
  and session keys can change. Host storage alone is no substitute for backups.

## 8. Contributor development

For a local demo, use a **fresh isolated** checkout and database, profile `1`
and the synthetic API value from section 2. After `make postgres`, run:

```sh
make chat-sample-data
make chat
make chat-ui
```

The sample uses the existing staging definitions and refuses a database with
staging or Chat tables. Ask “How many steps did I take on 2026-11-15?” The
fixture contains 4,137 steps and eight hours of sleep. Check the model's answer
against those facts. Never mix these rows with personal data or point a second
database at an existing data directory.

For **offline development** you can skip the cluster and credentials entirely.
Use Java 25 and Maven for backend and evaluation tests, Node 22.12+ and npm for
the frontend. The tests use synthetic inputs and stubs.

```sh
python3 -m unittest discover -s infrastructure/tests -v
make chat-unit-test
make chat-integration-test
make chat-eval-test
npm --prefix garmin-chat/frontend ci
npm --prefix garmin-chat/frontend test
```

With Airflow installed, `make test-infra` runs the `kubernetes_hello` smoke DAG
without Garmin access. See [Contributing](../CONTRIBUTING.md) for other checks.

## 9. Troubleshooting

| Symptom | Next step |
| --- | --- |
| Missing or invalid credentials | Check the exact filename, JSON syntax, mode `0600`, all placeholders and the integer profile in section 2. Restore existing values privately on a conflict. |
| Wrong context or unreachable cluster | Compare `docker context show`, `kind get clusters` and `kubectl config get-contexts`. Make targets `kind-garmin-ai-analytics`. For an existing node with a missing context, run `kind export kubeconfig --name garmin-ai-analytics`. |
| Missing namespace or Secret | Run `make kuber` with the original file. Inspect names with `kubectl --context kind-garmin-ai-analytics get secrets -A`. Never paste Secret contents into an issue. |
| PostgreSQL not ready | Run `make postgresql-status` and `make database-storage-check`. Check port 5432, UID and mount markers. Never delete data or regenerate a marker to bypass a failure. |
| Airflow startup failed | Check events, then `make airflow-logs` once the scheduler exists. Check metadata credentials and Fernet settings with `make airflow-credentials-check`. Retry `make airflow`. |
| Chat startup failed | Verify both staging tables, profile and Secret. Check the [model Job and backend logs](../garmin-chat/docs/setup.md#deploy-and-open-for-human-review). Retry `make chat` after fixing the cause. |
| Ollama OOM or pending | Check `make infra-resources` and Pod events. The default `qwen3:4b-instruct-2507-q4_K_M` uses an 8192-token context and a 4608 MiB (4.5 GiB) limit. Free VM memory or adjust [local overrides](../garmin-chat/docs/configuration.md) and redeploy Chat. |
| Forwarding failed or disconnected | Wait for frontend readiness and retry `make chat-ui`. If 5173 is busy, use the printed fallback address or request `make chat-ui CHAT_PORT=5174`. |

## 10. Advanced documentation

- [Credential mapping and recovery](credentials.md) · [Storage and rebuilds](database-storage.md) · [Database maintenance](postgresql.md)
- [Colima and resource planning](local-operations.md) · [DAG operations](ingestion-guide.md)
- [Chat configuration](../garmin-chat/docs/configuration.md) · [Chat testing](../garmin-chat/docs/testing.md) · [AI evaluation](../ai-evaluation-framework/README.md)
