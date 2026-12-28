# Garmin AI Analytics

**Your data. Your insights. Your goals.**

A free, community-driven platform that helps Garmin users better understand their activity, recovery and health trends through data analytics and AI.

- **For Garmin users** — understand what your data means, not just see numbers
- **For developers** — contribute to a real open-source AI and data engineering platform
- **For personal development** — explore how data and AI can help people pursue measurable goals

## Current status

**Local prototype under active development.** The first milestone is an
end-to-end Garmin data and AI explanation demo; public multi-user access is a
future goal.

Daily-summary and sleep ingestion preserve original JSON; both datasets are
loaded into PostgreSQL. The React chat uses Spring AI tool calling to retrieve
recorded sleep and daily-summary readings for the local Ollama model.
Real-model testing still finds routing and
factual explanation failures; reliable answers remain an active work item.

[Product vision](https://github.com/andreysirak/garmin-ai-analytics/issues/44) ·
[First demo](https://github.com/andreysirak/garmin-ai-analytics/issues/18) ·
[Project board](https://github.com/users/andreysirak/projects/2)

## Architecture

![Garmin AI Analytics — High-Level Architecture](docs/images/Garmin%E2%80%93Airflow%20Direct%20Data%20Connection.png)

### Detailed architecture

The [architecture guide](docs/architecture.md) contains the current Airflow DAG and Garmin Chat workflow. For component-level details, see the [ingestion guide](docs/ingestion-guide.md), [chat documentation](garmin-chat/README.md) and [AI evaluation framework](ai-evaluation-framework/README.md).

> **Open analytical goal:** “Do days with more physical activity tend to be followed by better-quality sleep?” This requires validated overnight sleep data, supported quality indicators, next-night pairing and statistical analysis; longer sleep alone does not establish better quality.

<a id="local-hardware-and-vm-capacity"></a>
<a id="colima-and-docker-configuration"></a>
<a id="cpu-scheduling-and-troubleshooting"></a>
<a id="verified-local-configuration-2026-11-17"></a>
<a id="4-run-the-pipeline"></a>
<a id="development-and-verification"></a>
<a id="quick-start"></a>
<a id="prerequisites"></a>
<a id="1-configure-credentials-once"></a>
<a id="2-prepare-the-cluster"></a>
<a id="3-deploy-postgresql-and-airflow"></a>
<a id="one-command-alternative"></a>

## Run locally

Requires Docker, kind, kubectl, Helm, Python and psql.
See [Getting Started](docs/getting-started.md) for installation details.

### 1. Configure credentials

For a new installation:

```sh
(umask 077 && cp -n config/credentials.example.json config/credentials.local.json)
chmod 600 config/credentials.local.json
```

Fill in the database passwords, Garmin API key and profile ID.
For development without Garmin access, follow the
[synthetic-data setup](docs/getting-started.md#8-contributor-development).
Existing installations must preserve their working credentials.

### 2. Start the services

Run each command separately:

```sh
make kuber       # Kubernetes + Secrets
make postgres    # Analytics PostgreSQL
make airflow     # Optional: Airflow + metadata PostgreSQL
make chat        # Garmin Chat + Ollama
```

Before the first `make chat`, load Garmin readings through Airflow
or run `make chat-sample-data` on a fresh synthetic database.
Airflow is not required for Chat when readings are already available.

### 3. Open the applications

```sh
make chat-ui              # Chat: open the printed localhost URL
make airflow-ui           # Airflow: http://localhost:8080
make airflow-password     # Show the existing Airflow admin password
```

Keep the chat forwarding terminal open. Use `make help` for restart,
status and maintenance commands.

Database files and raw archives are host-backed. Review the
[storage guide](docs/database-storage.md) before deleting or rebuilding
an existing cluster.

## Technology stack

| Layer | Technologies |
| --- | --- |
| Ingestion and orchestration | Java 25, Maven, JDK HTTP Client, Jackson; Airflow 3, Python DAGs, LocalExecutor, KubernetesPodOperator |
| Chat backend | Spring Boot 4.2, Spring AI 2.1, Spring Session JDBC, Bean Validation, Actuator |
| Chat frontend | React 19, JavaScript, Vite, Nginx |
| Local inference | Ollama, quantized Qwen3 4B Instruct |
| Storage and analytics | PostgreSQL, JSONB staging, read-only parameterized SQL; original JSON archives and success markers |
| Runtime and deployment | Kubernetes, kind, Docker, Colima or Docker Desktop; Helm, Kustomize, Make |
| Security | Kubernetes Secrets, RBAC, ValidatingAdmissionPolicy, dedicated database roles |
| Verification and CI | JUnit 5, Mockito, Spring Boot Test, pytest, Vitest, React Testing Library, Ruff, SpotBugs, PMD; GitHub Actions |

Why these choices? See the decisions on
[Java ingestion](docs/decisions/0002-java-garmin-data-ingestion.md) and
[local Kubernetes and cloud migration](docs/decisions/0001-kubernetes-execution.md).
Cloud portability guides component boundaries; moving to managed services will
still require changes to storage, IAM, secrets and execution settings.

## Quality and evaluation

Code, SQL and model behaviour need different checks. Java/Python and infrastructure
checks run in GitHub Actions; a separate Airflow smoke workflow is manually
triggered. Chat verification commands are documented in the
[chat verification guide](garmin-chat/docs/testing.md#offline-verification) and
[contribution guide](CONTRIBUTING.md).

### AI evaluation architecture

The [independent AI evaluation framework](ai-evaluation-framework/README.md) documents its own [architecture diagram](ai-evaluation-framework/assets/approved-evaluation-architecture.svg), versioned synthetic cases and repeatable checks. The [controlled model evaluation](docs/evaluations/2026-11-19-garmin-chat/README.md) records observed routing and explanation failures. Offline tests do not establish real-model answer quality.

<a id="implemented-foundations"></a>

<a id="next-milestones"></a>

## Roadmap

The next steps build on ingestion, JSONB staging and the first chat integration:

- Establish repeatable AI regression evaluation and improve natural-language
  routing and answer reliability ([#74](https://github.com/andreysirak/garmin-ai-analytics/issues/74),
  [#66](https://github.com/andreysirak/garmin-ai-analytics/issues/66)).
- Measure and improve chat latency ([#67](https://github.com/andreysirak/garmin-ai-analytics/issues/67)).
- Extend historical backfill and data-quality checks; normalize staged data
  into reusable analytical datasets.
- Add derived processing, overnight sleep analysis and correctly aligned
  activity/sleep statistics.
- Build automated insights and recommendations grounded in validated analytics.

Future processing includes Apache Beam. Public access and multi-user capabilities
remain future work. See the [project board](https://github.com/users/andreysirak/projects/2)
for tracked investigations and tasks.

## Documentation

[Documentation index](docs/README.md) · [Local operations](docs/local-operations.md) ·
[Credentials](docs/credentials.md) · [PostgreSQL](docs/postgresql.md) ·
[Changelog](CHANGELOG.md)

## Contributions welcome

Interested in Java, Python, Airflow, Kubernetes, or data engineering? Contributions are welcome, from focused bug fixes and tests to documentation improvements. Explore the [open issues](https://github.com/andreysirak/garmin-ai-analytics/issues), propose an improvement, or submit a pull request. No invitation is needed—see [CONTRIBUTING.md](CONTRIBUTING.md) for a friendly first-contribution guide and review expectations.

## Project philosophy

Build incrementally, with clear component boundaries, testable business logic, data integrity, and operational reliability. Add infrastructure only where it serves a practical need.

This is an independent learning and portfolio project, **not a medical diagnosis or treatment service**.
