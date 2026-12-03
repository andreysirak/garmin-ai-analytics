# Architecture

## Current Airflow pipeline

![Current Airflow DAG: authentication unlocks parallel daily-summary and sleep ingestion; staging setup and daily-summary ingestion gate the PostgreSQL loader](images/airflow-daily-pipeline.png)

Airflow schedules independent Java 25 ingestion jobs in Kubernetes Pods. Authentication unlocks parallel daily-summary and sleep ingestion; the daily-summary loader waits for ingestion and staging setup before upserting the archived JSON into PostgreSQL.

## Garmin Chat workflow

### Approved target design (December 3, 2026)

The following diagram captures the approved **direction** for the Garmin Chat refactoring on `fix/chat-answer-quality`. It is a logical workflow, **not** a claim that every service or the LLM-based evaluator is already implemented.

```mermaid
flowchart TD
    A["GarminChatServiceImpl<br/>Facade / Orchestrator"] --> B["IntentExtractor<br/>LLM"]
    B --> C["IntentValidator<br/>Java"]
    C --> D["SQL Query Builder<br/>Trusted Java query construction"]
    D --> E["SQL Executor<br/>Read-only PostgreSQL"]
    E --> F["EvidenceValidator<br/>Java"]
    F --> G["EvaluatorOptimizer<br/>Nested AI workflow"]
    G --> H["Generator LLM<br/>Natural-language explanation"]
    H --> V["Deterministic factual verification<br/>Grounding gate"]
    V -->|Valid| J["Evaluator LLM<br/>Qualitative feedback"]
    V -->|Repairable, attempt remains| R["Revision<br/>Bounded feedback"]
    J --> K{"Evaluation"}
    K -->|NEEDS_IMPROVEMENT, attempt remains| R
    R --> H
    K -->|PASS and factually verified| P["Accepted explanation"]
    K -->|FAIL or limit reached| X["Deterministic fallback"]
    V -->|Invalid, limit reached| X
    P --> Z["ChatCompletion<br/>Final answer"]
    X --> Z
    G -.->|terminal and no-data paths handled by facade| Z
```

`GarminChatServiceImpl` stays the sole application facade and explicitly delegates each step through composition; it is **not** a loop over prompts. The query builder and SQL executor boxes denote distinct responsibilities, not mandatory new wrapper classes: retain the current trusted parameterized SQL, `MetricAggregationService`, and repository boundaries where they already suffice. The nested `EvaluatorOptimizer` owns bounded generation, factual verification, LLM qualitative evaluation, feedback, and at most one explanation revision. The generator writes an explanation, not merely metric ordering. Original database evidence is validated deterministically before generation; the natural-language explanation is judged by the LLM. The LLM verdict is not a mathematical guarantee of text correctness, so failed judgements use the deterministic evidence fallback. The safe fallback is generated from evidence and uses no additional model call.

Clarification, unsupported requests, no eligible measurements, exhausted context budgets, model/tool violations, timeouts and cancellation are controlled exits outside the diagram's normal happy path. Keep existing HTTP response contracts, server-selected profile, request isolation, and diagnostics. Preserve SOLID/SRP, high cohesion, low coupling, DRY/KISS/YAGNI; do not add a generic agent framework or a class per visual box.

**Current implementation:** intent extraction, intent validation, fixed parameterized PostgreSQL aggregation, evidence validation, LLM explanation, Java regex-based explanation verification, one revision, and deterministic fallback. The **target** replaces qualitative regex parsing with an LLM evaluator while retaining independent factual verification. Exact structured-output contracts and increased model-call budget remain subject to implementation review.

See [issue #95](https://github.com/andreysirak/garmin-ai-analytics/issues/95), the [Garmin Chat overview](../garmin-chat/README.md), [analytics reference](../garmin-chat/docs/analytics-reference.md), and [Chain Workflow ADR](decisions/0004-chat-chain-workflow.md). The prior workflow diagram and its explanation-verification description have been replaced here to avoid conflicting illustrations.

### Model integration

```mermaid
flowchart LR
    S[GarminChatServiceImpl] --> I[Intent extraction]
    S --> E[Evidence explanation]
    I --> M[Configured ChatModelExecutor]
    E --> M
    M --> C[Shared Spring AI ChatClient]
    C --> A[ChatModelTurnAdvisor]
    A --> P[Spring AI ChatModel]
    O[OllamaChatConfiguration] -. task options and schema .-> M
```

The request executor owns the shared deadline. Each model executor uses
the context for a single call. Ollama-specific options are wired in
configuration, and its health adapter uses a lightweight metadata check.
The [live schema smoke test](../garmin-chat/docs/testing.md#live-ollama-structured-output)
verifies inference separately.

PostgreSQL persistence across kind recreation is configured under
[database storage](database-storage.md): separate Mac-backed directories, static
PV/PVC bindings and mount/ownership/permission checks before startup. Local
PostgreSQL processes use the host UID supplied by Make so PostgreSQL's strict
directory-owner check also works with Colima SSHFS. The single private
setup file preserves credentials and the Fernet setting across rebuilds (empty
for fresh local installations, original key for existing encrypted metadata).
Existing node-local installations require a one-time migration.

`make stack-up` composes the existing startup targets; `make stack-restart`
reapplies them and restarts workloads in place. Both check creation-time kind
settings before deployment and require an explicit, backed-up rebuild when they
differ. The [manual Quick start](getting-started.md#quick-start) remains supported;
see [startup/restart and rebuild behavior](database-storage.md#startup-and-restart-55).

**Environment:** This is a local development deployment running on the developer's Mac, not a production-grade or always-on service. See [Kubernetes execution decision](decisions/0001-kubernetes-execution.md) for why local kind was chosen over managed cloud services and what a GCP Cloud Composer migration would require.

```
kind cluster "garmin-ai-analytics"
├── namespace airflow
│   ├── api-server (UI, NodePort 30080 -> localhost:8080)
│   ├── scheduler (LocalExecutor, runs tasks)
│   ├── dag-processor
│   └── postgresql (Airflow metadata, PVC)
├── namespace garmin-auth
│   ├── garmin-api-credentials Secret
│   ├── garmin-auth ServiceAccount
│   ├── auth ConfigMap and ValidatingAdmissionPolicy
│   └── auth Pod (GarminAuthOperator)
├── namespace airflow-jobs
│   ├── garmin-access-token Secret
│   └── ingestion Pods (ServiceAccount airflow-job)
│       ├── read-only garmin-access-token Secret mount
│       └── garmin-raw-data PVC (daily summary and sleep JSON)
└── namespace garmin-analytics (optional: make postgresql-up)
    ├── garmin-postgresql StatefulSet, NodePort Service and headless Service (Bitnami chart)
    ├── garmin-postgresql password Secret
    └── garmin-postgresql-data PVC (garmin_analytics database)
```

- Kustomize (`infrastructure/kubernetes`): namespaces, ServiceAccount, RBAC, volumes.
- Helm (`infrastructure/helm/airflow`): Airflow chart 1.22.0, Airflow 3.3.1, bundled PostgreSQL subchart.
- LocalExecutor runs up to four task workers in the scheduler Pod, which has a
  2 GiB memory limit. The bounded pool preserves parallel ingestion while avoiding
  the default 32-worker startup exhausting the local scheduler's memory budget.
- Separate Bitnami PostgreSQL chart 18.12.18, configured through
  `infrastructure/helm/postgresql/values.yaml` with the official PostgreSQL 17 image;
  its PVC and Secret are managed outside Helm to preserve them across rollback.
  See [deployment and rollback](postgresql.md) for commands and storage limits.
- The analytics Service is exposed to the Mac as `127.0.0.1:5432` through kind
  host port 5432 / NodePort 30432. A read-only preflight rejects older clusters
  without this mapping before deployment changes. Airflow connects internally
  using `garmin_analytics_loader` as `garmin_loader`; ownership is held by the
  NOLOGIN `garmin_owner`. The separate `garmin_analytics_schema` Connection
  uses `garmin_schema_manager` to assume that owner for versioned staging DDL.
- DAGs: `airflow/dags` is mounted from the host into the kind node and into Airflow.
- `garmin_daily_pipeline` owns the daily workflow from ingestion through future
  analytics stages. It currently runs token validation before either independent
  Java ingestion task. Independently, `ensure_daily_summary_staging` creates and
  verifies the full-response JSONB staging table in one transaction.
  `load_daily_summary_staging` waits for both setup and daily-summary ingestion,
  then validates and upserts that successful archive through `garmin_analytics_loader`.
- The auth Pod runs in `garmin-auth`; its ServiceAccount may get and update only
  the named `garmin-access-token` Secret in `airflow-jobs`.
- Airflow has a separate, namespace-scoped Pod-launcher Role in both job
  namespaces. Pod creation in `garmin-auth` is additionally constrained by a
  ValidatingAdmissionPolicy.
- `airflow-job` has no Secret write permissions; Java Pods receive a read-only token file.
- Airflow images include the Garmin Python operator packages.

Implemented ingestion flow: Garmin Personal API key -> cached bearer token ->
daily summary/sleep JSON -> syntax validation -> unchanged raw JSON files on
`garmin-raw-data`.
The analytics PostgreSQL instance can be deployed separately. The daily DAG
creates/verifies `staging.stg_garmin_daily_summary`: one row per user/date with
the full parsed response in `payload jsonb`. Nested Body
Battery events stay inside the payload. Raw archive bytes remain unchanged.
The `GarminDailySummaryLoadOperator` in the standalone `garmin-airflow-operators`
project inherits archive reading and database execution from `JsonArchiveLoadOperator`.
The DAG passes `json_file=ingest_daily_summary.output_json_file`; Airflow resolves
that named XCom reference to the successful ingestion file path. The loader opens
that exact absolute file path and requires an empty
`_SUCCESS` marker in its parent. The subclass
validates the profile/date key against the processing date and selects its
packaged `sql/daily_summary_upsert.sql` through the base constructor before
opening a transaction. Both setup and UPSERT SQL name the fixed
`staging.stg_garmin_daily_summary` table. Corrected responses replace the
entire payload on the same key. With LocalExecutor, the scheduler reads the
existing kind archive mount read-only and receives its host GID through Makefile.
Sleep loading and typed SQL views for selected metrics remain follow-up steps.

## Java ingestion boundaries

`garmin-integration/garmin-data-ingestion` contains the `java/` application and
`python/` operator package. `garmin_data_ingestion.GarminIngestionOperator` shares
the Kubernetes configuration for two independent DAG task instances. Each supplies
its endpoint and an explicit date query parameter: Daily Summary uses
`calendarDate`, while Sleep uses `date`. Both launch
`java -jar /app/garmin-data-ingestion.jar` with the existing image tags.

`GarminDataIngestionJob.main(args)` constructs `TokenServiceKubernetesImpl`, a JDK
`HttpClient`, and `FileWriterLocalImpl`, then calls `GarminDataIngestionApp.run(args)`.
The application receives the `common.service.TokenService` and `common.io.FileWriter`
interfaces through its constructor. Concrete implementations live in
`common.service.impl` and `common.io.impl`; only the entry point selects them.
Dependency construction remains explicit, without a DI framework.
The application owns CLI processing, token reading, fetching, JSON syntax checking,
writing the unchanged response, and marking the attempt complete. It closes the HTTP
client on success, help, and failure. The 10-second connection and 30-second request
timeouts are preserved.

Each invocation fetches the caller-supplied `--endpoint` path. The caller may
supply zero or more `--query-param key=value` options. `GarminApiIntegrationOptions`
holds them as a `Map<String, String>`, passed directly to `GarminClient.callGet`.
Keys must be nonblank and unique. Values remain opaque strings: empty values,
Unicode, spaces, and additional `=` characters are preserved and URL-encoded when
the request is built. Parameter order is retained. The archive `--date` is used
for the filename, independently of all request parameters.
`GarminApiIntegrationCliUtil` parses and validates all arguments and returns
ready-to-use options. Endpoint validation checks HTTP path syntax; it does not
recognize or restrict Garmin endpoints. Java has no endpoint registry, data-type
selection, or image-provided request defaults. Both existing image tags build
the same shared JAR. Their legacy JAR paths remain compatibility aliases; the
Python operator uses the shared JAR path directly.
Authentication continues to gate independent Sleep and Daily Summary tasks,
each with its own Airflow retries. Java performs no retries.

`GarminClient` owns the fixed base URI `https://personal.connectapi.garmin.com/`.
It combines that URI with the caller-supplied endpoint path. There is no runtime
base URL option. `GarminClient.callGet` resolves the endpoint against `BASE_URI`
and encodes the query parameters. CLI and token-file validation run before the
client is called, so the client does not repeat input checks or normalization.
HTTP tests mock the injected JDK `HttpClient` and capture the complete request;
there is no alternate-URL constructor or application client factory. Application
tests mock `TokenService` and can inject a failing `FileWriter`. Implementation
tests exercise mounted-file token loading and local writes using temporary files.

Apache Commons CLI handles required `--date`, `--output-dir`, and `--endpoint`,
optional repeatable `--query-param`, and standalone `--help`. Required-option, argument,
duplicate, blank, date, endpoint-path, and positional-argument checks happen before
HTTP requests. `TokenServiceKubernetesImpl` implements `TokenService` by reading the
bearer token from `GARMIN_TOKEN_FILE`, which Kubernetes provides through a read-only
Secret mount. It reads the mounted file without calling the Kubernetes API. Token
trimming, validation, and failure causes are preserved. Help requires neither a token
nor request arguments. Authentication and HTTP request semantics are unchanged.
The Python operator supplies the endpoint and query parameters as separate CLI
arguments without URL encoding. There is no Python base-URL setting.

`JsonValidationUtil` uses Jackson Core to check for exactly one complete JSON
value. Objects, arrays, scalars, and JSON `null` are accepted. There are no response
DTOs, field checks, response-date checks, or sleep-data classification.

`--output-dir` remains the final attempt directory. The application writes the original
UTF-8 response to `<output-dir>/<requested-date>.json` without adding subdirectories.
`FileWriterLocalImpl` implements `FileWriter` using Java NIO. It creates parent
directories and writes the unchanged UTF-8 response directly with `CREATE_NEW`.
The application accepts only a new or empty attempt directory. Existing attempts
are never overwritten or deleted. There are no temporary files or atomic moves.
Response whitespace, unknown fields, timestamps, nulls, and numeric representations
remain unchanged.

After syntax validation and a successful JSON write, the application creates an
empty `_SUCCESS` file in the same directory. A JSON write or marker-creation failure
propagates as an ingestion failure. Failed attempts remain unmarked and may contain
partial or complete JSON files. Downstream tasks must ignore directories without
`_SUCCESS`. Directory naming and uniqueness belong to the caller; each invocation,
including retries, must receive its own directory. Java does not allocate attempt
numbers or perform downstream reads.

## Python attempt allocation and handoff

The PVC stays mounted at `/data/raw/garmin` (`mount_path` in the operator),
independently of the final `--output-dir`. The operator requires a templated
`output_dir` parameter and forwards its rendered value unchanged. Path selection
belongs to `garmin_daily_pipeline`, which supplies:

```text
<mount_path>/<daily-summary|sleep>/<requested-date>/<try_number>
```

The DAG's `ATTEMPT_PATH` template uses `PROCESSING_DATE` and `ti.try_number`.
The requested date supports run configuration, parameters, and the logical-date/
start-date fallback, formatted as `YYYY-MM-DD`. Java writes `<requested-date>.json`
and `_SUCCESS` directly in the numbered directory. The layout has no run directory.
The same endpoint/date/try selects the same path across DAG runs; Java rejects a
nonempty attempt directory without overwriting its contents. Another download of
the same date requires a different try number.

The operator validates that the rendered path is absolute and lexically contained
within `mount_path`, normalizing `.` and `..` for the containment check. It then
forwards the original path unchanged. Validation does not inspect the scheduler
filesystem or resolve symlinks in the Pod filesystem. Java creates the directory
and persists its response. Earlier failed and successful attempts are retained,
including legacy layouts.

The operator runs synchronously and disables Pod reattachment. It uses the
DAG-supplied directory without allocating an alternative path when that directory
is occupied. Airflow alone decides retries; Pod failures propagate and no archive
XCom is published for a failed execution.
The existing namespace, ServiceAccount, Secret/file access, resources, security
settings, logging, startup timeout, and execution timeout are preserved.

After successful completion, Python calls
`ti.xcom_push(key="output_dir", value=self.output_dir)`. This string is the same
final attempt directory supplied to Java. Python also publishes the full path to
`<date>.json` under `output_json_file` after success, exposing the reference as
`self.output_json_file = self.output[OUTPUT_JSON_FILE_XCOM_KEY]`. Java owns creation
of the JSON file and `_SUCCESS` within that directory.
The provider may also publish its normal Pod name/namespace metadata. Java never
writes an Airflow XCom return file, and `do_xcom_push=False` disables the provider's
XCom sidecar. Existing consumers can keep pulling `output_dir`. The daily-summary
loader receives the file reference directly through its templated `json_file`
field and performs no internal XCom lookup. All readers need access to the archive
and **require an empty `_SUCCESS` in the file's parent before reading JSON**. An unmarked directory can contain partial or complete JSON; neither file
existence nor the presence of metadata proves completion.

`GarminApiException`, `InvalidResponseException`, and `IngestionExecutionException`
distinguish HTTP/transport, JSON-syntax, and configuration/archive failures.
Exceptions propagate out of `run` and `main`; the JVM produces a nonzero exit
status. No code assigns exit codes or calls `System.exit`. Uncaught exceptions
use the JVM's default stack trace; there is no custom exception handler or trace
copying utility.
JSON and CLI parsing report controlled errors without attaching parser exceptions,
whose messages can contain private payloads or argument values. HTTP/transport,
token-file, and archive failures retain their ordinary causes. Never include
payloads or credentials in exception messages or logs.
Token-file validation rejects non-ASCII and whitespace characters inside a token
before the HTTP client can quote an invalid Authorization value in an exception.

## Security

### Threat model and trust boundaries

The local cluster is intended for development. The Garmin API key and bearer
token are credentials; Garmin health/activity data in the PVC is sensitive
personal data. The design separates credential handling from Java ingestion:
the trusted bootstrap operator provisions the long-lived API key in
`garmin-auth`; the auth Pod exchanges it for a short-lived bearer token and
writes that token to a specific Secret in `airflow-jobs`; Java Pods receive
only a read-only file containing the bearer token.

The Airflow scheduler is trusted to run reviewed DAG/operator code, but it is
also allowed to create and observe task Pods. Anyone able to change trusted
DAG code, the auth image, Kubernetes policies, namespace labels, or cluster
RBAC can undermine this separation. Namespace boundaries and admission
policies reduce risk; they do not protect against cluster administrators,
node-level compromise, or a compromised trusted scheduler or auth image.

### Local credential bootstrap

External secret-manager integration is intentionally deferred for simplicity in
the current local environment. One protected file supplies setup/rebuild values;
Kubernetes Secrets remain the runtime delivery mechanism. Fresh local installations
use an explicitly empty Fernet key, storing connection passwords and Variables
unencrypted in metadata to avoid a key-generation step. Existing encrypted
installations retain their original key. The developer manages file backups
and credential rotation. See [the local workaround and future integration boundary](credentials.md#why-this-local-workaround-exists).

Copy `config/credentials.example.json` to the ignored
`config/credentials.local.json` and set its permissions to `0600`. It contains
`garmin.api_key`, the five configured PostgreSQL passwords, and Airflow's Fernet
setting (empty for fresh local setup). Each deployment validates its required
fields and checks live Secrets before applying changes. Missing Secrets are
created through stdin; mismatches fail
with entry names only. Existing Secret values are never overwritten. Analytics
deployment does not require a Garmin key. Role passwords and Airflow's managed
passwords come from this same file without interactive setup. The checked-in
`config/connections.example.json` defines both Garmin connections; optional local
overrides are merged, passwords resolved in memory, and the validated payload sent
through stdin directly to Airflow's model. No credential snapshot or JSON import
file is generated. See [account mapping and adoption](credentials.md).

The config file is local plaintext and remains sensitive despite its file
permissions and Git ignore rule. Protect the workstation, backups, and editor
swap files; do not commit, copy into an image, or attach it to logs/issues.
Kubernetes Secret values are base64-encoded in API representations, not
encrypted merely by being stored as a Secret.

### Namespace and credential separation

`garmin-api-credentials`, the `garmin-auth` ServiceAccount, auth ConfigMap,
and authentication Pod are in `garmin-auth`. The API key is injected into the
auth container from the named Secret; the token manager needs it to call
Garmin. Neither Java ingestion Pod references that Secret or receives the
long-lived API key.

The bearer-token Secret stays in `airflow-jobs`, alongside the summary and
sleep Pods and the raw-data PVC. The Java Pods mount only the
`access-token` key read-only and use the `airflow-job` ServiceAccount, which
has no Secret write permissions and does not automount a Kubernetes API
token.

### RBAC and Pod-creation controls

The `garmin-token-manager` Role in `airflow-jobs` grants the `garmin-auth`
ServiceAccount only `get` and `update` on the named `garmin-access-token`
Secret. It does not grant create, list, watch, delete, or access to other
Secrets. Bootstrap must create the token Secret before authentication runs;
the token manager's create-if-missing code path cannot succeed under this
Role if that bootstrap prerequisite is missing.

The Airflow scheduler has a namespace-scoped Pod launcher Role in
`airflow-jobs` for the Java tasks and a separate Role in `garmin-auth` for
auth Pod creation and monitoring. Kubernetes warns that workload creation
can imply access to namespace Secrets and ServiceAccounts through the Pods
that a principal can launch; see
[RBAC good practices](https://kubernetes.io/docs/concepts/security/rbac-good-practices/#workload-creation).
Therefore, the API-key Secret is not placed in `airflow-jobs`.

The `garmin-auth-pod-restrictions` ValidatingAdmissionPolicy is selected by a
label on the `garmin-auth` namespace and bound with `Deny` validation. On Pod
creation it requires the Airflow scheduler identity and constrains the
ServiceAccount, single container, local image and command, API-key Secret
reference, auth ConfigMap, and restricted security context. It allows only the
read-only projected Kubernetes API-token mount injected for the
`garmin-auth` ServiceAccount. A namespace LimitRange applies the token
manager's CPU and memory requests/limits and bounds them to the approved values.
It rejects extra containers, volumes, host access, privileged settings, and
other Secret references. The accompanying
`infrastructure/scripts/verify_garmin_auth_admission.py` script checks RBAC
with `kubectl auth can-i` and submits an allowed Pod and hostile variants as
server-side dry runs; run it with `make auth-policy-verify`.

This is a meaningful restriction on what Airflow can launch, not a complete
security boundary. Airflow can still request the approved authentication
workload, which consumes the Garmin credential. The policy is limited to Pod
creation and depends on cluster administrators protecting the policy,
binding, namespace label, RBAC, and local image. The development image uses a
mutable local tag, not a content-pinned digest. Admission and effective RBAC
must be verified in the target cluster; successful manifest rendering alone
does not prove enforcement.

### Token handling, exposure, and rotation

The auth Pod reuses a cached bearer token while it remains valid beyond the
30-minute safety margin. Otherwise it authenticates and updates the token
Secret, including the expiration timestamp. Airflow does not pass tokens via
XCom, command-line arguments, or task logs. The ingestion Pods receive the
token only through a read-only Secret volume; the auth application avoids
logging credentials.

Kubernetes administrators and principals with relevant Secret read
permissions can access Secret values. Pod creation, exec, debugging, node
access, API audit settings, backups, and control-plane storage also affect
credential exposure risk. The current bootstrap deliberately does not rotate
an existing API-key Secret: rotation must be a conscious operator action,
coordinated with Garmin and the cluster. Replacing the bearer token is handled
by the token manager as it approaches expiry.

### Production hardening

Before using this design in a shared or production cluster, configure
Kubernetes Secret encryption at rest with managed key rotation; restrict and
audit API, node, exec, and log access; protect RBAC, admission policy and
namespace labels; use immutable, verified image digests and a trusted image
registry; harden and patch cluster nodes/control plane; and establish backup,
incident-response, and Garmin credential-rotation procedures. Review the
effective permissions and admission behavior after Kubernetes or Airflow
upgrades.
