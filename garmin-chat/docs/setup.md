# Garmin Chat deployment details

Use [Getting Started](../../docs/getting-started.md) for installation and synthetic
data. See [application access](../../docs/getting-started.md#5-access-the-applications)
for local URLs and password commands. This page covers the database contract and how to inspect
a deployment. See also [configuration](configuration.md) and [testing](testing.md).

## Configuration and prerequisites

Chat uses the `garmin-analytics` namespace and its existing PostgreSQL server.
It needs both `staging.stg_garmin_daily_summary_v2` and `staging.stg_garmin_sleep`.
The configured positive profile ID must occur in at least one of them.
`make chat` checks this after PostgreSQL is ready and before building images.
The profile comes from server configuration. Neither the browser nor the model
chooses it. Direct backend development uses `GARMIN_CHAT_PROFILE_ID`.

## Application login and schema

`make kuber` creates a missing `garmin-chat-database` Secret from the
[private file](../../docs/credentials.md). Its keys are `username`
(`garmin_chat_app`), `password` and `profile-id`. The backend references these
keys through Kubernetes. Keep credentials out of Helm values.
If a value conflicts, recover the working file and check existing credentials
before attempting a deliberate change. Bootstrap never patches the Secret.

`make chat` uses the existing [role setup](../sql/create-app.sql) and
[session SQL](../sql/001-chat.sql) as the administrator. It verifies existing
passwords, initializes an unset application password and grants SELECT on the
two staging tables, DML on session tables and sequence usage. The role cannot
write staging or create schema objects. Excess privileges or memberships stop
setup. Review PUBLIC grants and the [analytics roles](../../docs/postgresql.md)
if this check fails.

These scripts initialize missing objects and retain existing sessions.
They do not migrate incompatible legacy schemas. Back up conversations and
review legacy roles, ownership and schema differences before upgrading.
Check upstream JDBC schema changes when upgrading Spring AI or Spring Session.

## Deploy and open (for human review)

`make chat` lints the chart, builds and loads both local app images and waits
up to 30 minutes for Helm readiness and the model Job. A build ID refreshes
the backend and frontend. The optional ignored `garmin-chat/values.local.yaml`
overrides defaults. Use `make chat CHAT_VALUES=/private/path/values.yaml` for
another file or `make chat CHAT_VALUES=` for the checked-in defaults.
Only the [standard database settings](configuration.md#database-settings) are
supported by automatic setup.

The Job runs per revision and asks Ollama to pull only a missing model. The
`standard` model PVC survives Pod replacement and Helm uninstall. Expect to
download the model again after cluster deletion. Inspect status and logs with:

```sh
kubectl --context kind-garmin-ai-analytics -n garmin-analytics get deployments,pods,jobs,pvc
kubectl --context kind-garmin-ai-analytics -n garmin-analytics logs deployment/garmin-chat-backend --tail=50
kubectl --context kind-garmin-ai-analytics -n garmin-analytics logs -l app.kubernetes.io/instance=garmin-chat,app.kubernetes.io/component=model-pull --all-containers=true --prefix --tail=50
```

Keep logs private. For pending Pods or memory pressure, see [local operations](../../docs/local-operations.md).
Correct the cause of a failed pull and rerun `make chat` for a new Job.
Run `make chat-ui` in a separate terminal and leave it open while using Chat.
Readiness does not establish
inference quality. Use the [tool-calling smoke test](testing.md#live-ollama-tool-calling)
to check a model with synthetic readings.

## Manual Helm deployment

Use this path for a database or Secret you manage yourself. Skip `make chat`
on every deployment of this configuration. It targets the standard local
database and will not reuse custom settings from an earlier Helm release.

1. Verify the target database has both staging tables, the selected profile,
   the session tables and the application permissions described above. The
   [local role script](../sql/create-app.sql) assumes `garmin_analytics` and
   `garmin_chat_app`. Have the database administrator verify equivalent grants
   for your actual database and login.
2. Provide an existing Secret in `garmin-analytics` with the application login,
   password and positive profile ID. In the ignored `garmin-chat/values.local.yaml`,
   configure the [database settings](configuration.md#database-settings) to
   reference the target URL, Secret and keys. Omit `localBootstrap`. Include any
   model or resource overrides you want to retain.
3. From the repository root, with the local kind cluster ready, build the images
   and deploy the chart directly. This updates the same `garmin-chat` release.
   Switching databases changes which sessions and history are visible.

```sh
make kind-load-chat-images
helm --kube-context kind-garmin-ai-analytics upgrade --install garmin-chat infrastructure/helm/garmin-chat \
  --namespace garmin-analytics --reset-values -f garmin-chat/values.local.yaml \
  --set-string buildId="$(python3 -c 'import uuid; print(uuid.uuid4())')" \
  --wait --wait-for-jobs --timeout 30m
```

This path skips role, password, schema and profile preparation. After Helm
finishes, [open Chat](../../docs/getting-started.md#5-access-the-applications).
