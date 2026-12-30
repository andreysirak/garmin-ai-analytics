# Garmin AI Analytics

**Your data. Your insights. Your goals.**

A free, community-driven, open-source platform for personal health, fitness and
activity analytics powered by AI. Starting with Garmin, the project aims to give
people control over their data, storage and AI providers.

- **For users** — understand your data, not just see numbers.
- **For developers** — build and improve a real AI and data engineering platform.
- **For learners** — explore programming and data engineering through practical,
  project-based contributions.

## Current status

**Local prototype under active development.** The first milestone is an
end-to-end Garmin data and AI explanation demo; public multi-user access is a
future goal.

Daily-summary and sleep ingestion preserve original JSON; both datasets are
loaded into PostgreSQL. The React chat uses Spring AI tool calling to retrieve
recorded sleep and daily-summary readings for the local Ollama model.
Natural-language routing and answer reliability remain active work items.

[Platform vision](https://github.com/andreysirak/garmin-ai-analytics/issues/139) ·
[Garmin product vision](https://github.com/andreysirak/garmin-ai-analytics/issues/44) ·
[First demo](https://github.com/andreysirak/garmin-ai-analytics/issues/18) ·
[Project board](https://github.com/users/andreysirak/projects/2)

## Future vision

An AI-first personal analytics platform. Users create an account and connect
their own AI provider; their personal assistant then guides them through the
rest of the setup and helps manage their data.

```mermaid
flowchart TD
    A["Create a personal account"] --> B["Connect your AI provider"]
    B --> C["Meet your personal AI assistant"]
    C --> D["Connect wearable devices"]
    D --> E["Connect your database and file storage"]
    E --> F["Synchronize your data"]
    F --> G["Explore analytics and AI insights"]
```

Registration and AI connection use standard UI forms. After that, the
assistant guides onboarding through authorized application tools, with secure
forms for credentials. Settings and dashboards remain available alongside chat.

## Architecture

![Garmin AI Analytics — High-Level Architecture](docs/images/Garmin%E2%80%93Airflow%20Direct%20Data%20Connection.png)

### Detailed architecture

The [architecture guide](docs/architecture.md) contains the current Airflow DAG and Garmin Chat workflow. For component-level details, see the [ingestion guide](docs/ingestion-guide.md) and [chat documentation](garmin-chat/README.md).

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

<a id="quality-and-evaluation"></a>

## Quality and verification

Java/Python and infrastructure checks run in GitHub Actions; a separate Airflow
smoke workflow is manually triggered. See the [chat verification guide](garmin-chat/docs/testing.md#offline-verification)
and [contribution guide](CONTRIBUTING.md). Offline checks do not establish
real-model answer quality.

<a id="implemented-foundations"></a>

<a id="next-milestones"></a>

## Roadmap

- **Personal accounts** — registration, login, and private chat history.
- **Wearable integrations** — Garmin first, followed by other smartwatch
  providers and file imports.
- **Your own data storage** — connect your personal database and file or object
  storage.
- **Your own AI** — choose OpenAI, Claude, Gemini or your own Ollama instance,
  using your own credentials.
- **Personal analytics** — dashboards, historical trends, activity and sleep
  insights based on validated data.
- **Data synchronization** — manage integrations, run historical backfills,
  schedule updates and monitor or retry your own Airflow runs from the UI.
- **Flexible deployment** — self-host the platform or explore a shared community
  cloud while retaining control of personal data.
- **Learning Hub** — practical tutorials, exercises and beginner-friendly
  contributions based on the project and synthetic data.

These are planned capabilities. Shared cloud access requires validation of
provider terms and privacy requirements.

[Platform vision #139](https://github.com/andreysirak/garmin-ai-analytics/issues/139) ·
[Project board](https://github.com/users/andreysirak/projects/2)

## Documentation

[Documentation index](docs/README.md) · [Local operations](docs/local-operations.md) ·
[Credentials](docs/credentials.md) · [PostgreSQL](docs/postgresql.md) ·
[Changelog](CHANGELOG.md)

## Contributions welcome

Interested in Java, Python, Airflow, Kubernetes, or data engineering? Contributions are welcome, from focused bug fixes and tests to documentation improvements. Explore the [open issues](https://github.com/andreysirak/garmin-ai-analytics/issues), propose an improvement, or submit a pull request. No invitation is needed—see [CONTRIBUTING.md](CONTRIBUTING.md) for a friendly first-contribution guide and review expectations.

## Project philosophy

**Build together. Own your data. Analyze privately.**

- **Open source:** share code and knowledge, not personal health data.
- **Data ownership:** keep personal data and credentials under the user's control;
  support independent storage, databases and AI providers as the project evolves.
- **Learning by contributing:** connect practical learning materials to real code,
  synthetic datasets and focused contribution opportunities.
- **Incremental engineering:** prioritize clear component boundaries, testable
  business logic, data integrity and operational reliability. Add infrastructure
  only where it serves a practical need.

This is an independent, non-commercial community and learning project,
**not a medical diagnosis or treatment service**.
