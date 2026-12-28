CLUSTER := garmin-ai-analytics
CONTEXT := kind-$(CLUSTER)
KIND_CONFIG := infrastructure/kind/cluster.yaml
KIND_CONFIGURATION_CHECK := python3 infrastructure/scripts/check_kind_configuration.py
HOST_GID := $(shell id -g)
AIRFLOW_RAW_GROUP := --set 'scheduler.securityContexts.pod.supplementalGroups[0]=$(HOST_GID)'
NAMESPACE := airflow
AIRFLOW_CHART_VERSION := 1.22.0
AIRFLOW_CHART_REPO := https://airflow.apache.org
AIRFLOW_CHART := airflow --repo $(AIRFLOW_CHART_REPO) --version $(AIRFLOW_CHART_VERSION)
KUBECTL := kubectl --context $(CONTEXT)
HELM := helm --kube-context $(CONTEXT)
POSTGRESQL_NAMESPACE := garmin-analytics
POSTGRESQL_RELEASE := garmin-postgresql
POSTGRESQL_CHART := oci://registry-1.docker.io/bitnamicharts/postgresql
POSTGRESQL_CHART_VERSION := 18.12.18
POSTGRESQL_VALUES := infrastructure/helm/postgresql/values.yaml
POSTGRESQL_REVISION ?= 0
AIRFLOW_CONNECTIONS_FILE ?= config/connections.json
CREDENTIALS_FILE ?= config/credentials.local.json
SCHEDULER_EXEC := $(KUBECTL) -n $(NAMESPACE) exec airflow-scheduler-0 -c scheduler --
JAVA_MAVEN_IMAGE := maven:3.9-eclipse-temurin-25
AIRFLOW_URL := http://localhost:8080
DAG_ID ?= garmin_daily_pipeline
DATABASE_STORAGE := python3 infrastructure/scripts/local_database_storage.py
STORAGE_CHECK := $(DATABASE_STORAGE) check --cluster "$(CLUSTER)" --context "$(CONTEXT)"
DATABASE_STORAGE_UID := $(shell id -u)
# Colima SSHFS presents database files as the Mac owner, so PostgreSQL must use that UID.
POSTGRESQL_STORAGE_USER := --set primary.podSecurityContext.runAsUser=$(DATABASE_STORAGE_UID) \
                          --set primary.containerSecurityContext.runAsUser=$(DATABASE_STORAGE_UID)
AIRFLOW_POSTGRESQL_STORAGE_USER := --set postgresql.primary.podSecurityContext.runAsUser=$(DATABASE_STORAGE_UID) \
                                  --set postgresql.primary.containerSecurityContext.runAsUser=$(DATABASE_STORAGE_UID)
CHAT_CHART := infrastructure/helm/garmin-chat
CHAT_RELEASE := garmin-chat
CHAT_VALUES ?= $(wildcard garmin-chat/values.local.yaml)
CHAT_BOOTSTRAP_FLAGS := $(if $(strip $(CHAT_VALUES)),-f "$(CHAT_VALUES)") --set localBootstrap=true
CHAT_FRONTEND_IMAGE := garmin-chat-frontend:local
CHAT_BACKEND_IMAGE := garmin-chat-backend:local
CHAT_PORT ?= 5173

CREDENTIALS = KUBE_CONTEXT="$(CONTEXT)" CREDENTIALS_FILE="$(CREDENTIALS_FILE)" \
              AIRFLOW_CONNECTIONS_FILE="$(AIRFLOW_CONNECTIONS_FILE)" \
              python3 infrastructure/scripts/database_credentials.py
POSTGRESQL_VERIFY_HOST = KUBE_CONTEXT="$(CONTEXT)" python3 infrastructure/scripts/verify_postgresql_host.py
CHAT_WORKLOADS := deployment/$(CHAT_RELEASE)-backend deployment/$(CHAT_RELEASE)-frontend
AIRFLOW_OPERATORS := statefulset/airflow-scheduler deployment/airflow-dag-processor
AIRFLOW_WORKLOADS := $(AIRFLOW_OPERATORS) deployment/airflow-api-server
POSTGRESQL_WORKLOAD := statefulset/$(POSTGRESQL_RELEASE)

# Live evaluations are opt-in; choose a new output directory for each capture.
EVAL_OUTPUT ?=
EVAL_MODEL ?= qwen2.5:1.5b-instruct-q4_K_M
EVAL_OLLAMA_URL ?= http://127.0.0.1:11434
EVAL_APPLICATION_URL ?= http://127.0.0.1:8081
EVAL_REPETITIONS ?= 3
EVAL_STAGE ?= all
EVAL_SPLIT ?= regression
EVAL_TIMEOUT ?= 120
EVAL_TEMPERATURE ?= 0
EVAL_NUM_CTX ?= 32768
EVAL_NUM_PREDICT ?= 1024
EVAL_NUM_GPU ?= 0
EVAL_DEPLOYMENT_ID ?=
EVAL_SYNTHETIC_DATABASE ?= no
EVAL_MAVEN_FLAGS ?=
EVAL_MODULE := ai-evaluation-framework
EVAL_MAVEN = mvn -B -ntp $(EVAL_MAVEN_FLAGS) -f $(EVAL_MODULE)/pom.xml
CHAT_MAVEN = mvn -B -ntp $(EVAL_MAVEN_FLAGS) -f garmin-chat/backend/pom.xml
EVAL_JAVA = $(if $(JAVA_HOME),"$(JAVA_HOME)/bin/java",java)
EVAL_CLI = $(EVAL_JAVA) -jar $(EVAL_MODULE)/target/ai-evaluation.jar

.PHONY: help kuber postgres airflow chat destroy restart-chat restart-airflow restart-postgres
help:
	@printf '%s\n' \
	  'BOOTSTRAP' \
	  '  make kuber             Kubernetes + Secrets' \
	  '  make postgres          Analytics PostgreSQL' \
	  '  make airflow           Airflow + metadata PostgreSQL (optional)' \
	  '  make chat              Garmin Chat + Ollama' \
	  '' \
	  'LIFECYCLE' \
	  '  make destroy           Destroy local Kubernetes stack; preserve verified host data' \
	  '  make restart-chat      Restart backend + frontend' \
	  '  make restart-airflow   Restart Airflow services' \
	  '  make restart-postgres  Restart analytics PostgreSQL' \
	  '' \
	  'ACCESS' \
	  '  make chat-ui              Forward Garmin Chat to localhost' \
	  '  make airflow-ui           Open Airflow' \
	  '  make airflow-password     Show the existing Airflow admin password' \
	  '  make postgresql-password  Show the existing analytics administrator password' \
	  '' \
	  'INFRASTRUCTURE AND DIAGNOSTICS' \
	  '  make cluster-status    Show kind nodes' \
	  '  make infra-status      List namespaces, Helm releases and Pods' \
	  '  make infra-resources   Show capacity, requests, limits and available usage' \
	  '  make infra-validate    Render infrastructure manifests' \
	  '  make database-storage-check   Verify mounts, identities and write access' \
	  '  make auth-policy-verify       Check live auth RBAC and admission' \
	  '' \
	  'POSTGRESQL' \
	  '  make postgresql-status        Inspect release history, Pods and storage' \
	  '  make postgresql-roles         Apply analytics roles and grants' \
	  '  make postgresql-verify        Test Pod replacement and rollback (disruptive, needs Airflow)' \
	  '  make postgresql-rollback      Roll back Helm release (POSTGRESQL_REVISION=N)' \
	  '' \
	  'AIRFLOW AND DAGS' \
	  '  make airflow-logs             Follow scheduler logs' \
	  '  make airflow-connections-import  Import missing Connections' \
	  '  make test-infra               Run the kubernetes_hello smoke DAG' \
	  '  make airflow-dag-reset        Delete history for DAG_ID (destructive)' \
	  '  make infra-down               Uninstall Airflow and metadata server, keep volumes' \
	  '' \
	  'DEVELOPMENT AND BUILDS' \
	  '  make java-verify              Verify ingestion with Maven in Docker' \
	  '  make java-package-ingestion   Package the ingestion JAR' \
	  '  make docker-build             Build both ingestion images' \
	  '  make kind-load-ingestion-java-images  Build and load both ingestion images' \
	  '  make airflow-image            Build Airflow with Garmin operators' \
	  '  make kind-load-airflow-image  Build and load Airflow' \
	  '  make airflow-operator-rollout Restart scheduler and DAG processor' \
	  '  make auth-image               Build token manager' \
	  '  make kind-load-auth-image     Build and load token manager' \
	  '  make chat-images              Build backend and frontend' \
	  '  make kind-load-chat-images    Build and load both Chat images' \
	  '' \
	  'CHAT AND AI EVALUATION' \
	  '  make chat-sample-data         Seed a fresh synthetic database only' \
	  '  make chat-validate            Lint and test Chat deployment offline' \
	  '  make chat-unit-test           Run backend unit tests' \
	  '  make chat-integration-test    Run offline integration tests' \
	  '  make chat-eval-test           Test evaluation CLI and stubs' \
	  '  make chat-eval-component-test Verify backend components' \
	  '  make chat-eval-build          Package evaluation CLI' \
	  '  make chat-eval-list           List evaluation cases' \
	  '  make chat-eval-model          Evaluate local model (set EVAL_OUTPUT)' \
	  '  make chat-eval-application    Evaluate isolated synthetic deployment' \
	  '' \
	  'MAINTENANCE' \
	  '  make docs-check               Check local Markdown links and anchors' \
	  '  make analytics-credentials-check  Compare analytics credentials' \
	  '  make airflow-credentials-check    Compare Airflow credentials' \
	  '  make postgresql-loader-password   Rotate loader password interactively' \
	  '  make postgresql-schema-manager-password  Rotate schema password interactively'

# BOOTSTRAP — run one stage at a time, in order.
kuber:
	$(CREDENTIALS) validate --scope all
	$(KIND_CONFIGURATION_CHECK) --cluster "$(CLUSTER)" --context "$(CONTEXT)" --config "$(KIND_CONFIG)" --allow-missing
	@clusters=$$(kind get clusters) || exit 1; \
	if ! printf '%s\n' "$$clusters" | grep -Fxq "$(CLUSTER)"; then \
		$(MAKE) create-kind; \
	fi
	$(MAKE) cluster-ready database-storage-check
	$(KUBECTL) apply -f infrastructure/kubernetes/postgresql/namespace.yaml -f infrastructure/kubernetes/base/namespaces.yaml
	$(CREDENTIALS) apply --scope all

postgres: analytics-credentials-check
	$(MAKE) cluster-ready
	$(STORAGE_CHECK) --database garmin-analytics
	python3 infrastructure/scripts/check_postgresql_host_port.py --cluster "$(CLUSTER)" --context "$(CONTEXT)"
	$(KUBECTL) apply -k infrastructure/kubernetes/postgresql
	$(HELM) upgrade --install $(POSTGRESQL_RELEASE) $(POSTGRESQL_CHART) \
		--version $(POSTGRESQL_CHART_VERSION) -f $(POSTGRESQL_VALUES) \
		$(POSTGRESQL_STORAGE_USER) \
		--set 'primary.podSecurityContext.supplementalGroups[0]=$(HOST_GID)' \
		--set-string storageIdentity="$$($(DATABASE_STORAGE) identity --database garmin-analytics)" \
		--namespace $(POSTGRESQL_NAMESPACE) --wait --timeout 5m
	$(MAKE) postgresql-roles
	$(POSTGRESQL_VERIFY_HOST)

airflow: airflow-credentials-check
	$(MAKE) postgres-ready
	$(STORAGE_CHECK) --database airflow
	$(MAKE) kind-load-ingestion-java-images kind-load-airflow-image kind-load-auth-image
	$(KUBECTL) apply -k infrastructure/kubernetes/overlays/local
	$(HELM) upgrade --install airflow $(AIRFLOW_CHART) \
		--namespace $(NAMESPACE) -f infrastructure/helm/airflow/values.yaml \
		--set-string garminRawDataGid=$(HOST_GID) $(AIRFLOW_RAW_GROUP) \
		$(AIRFLOW_POSTGRESQL_STORAGE_USER) \
		--set 'postgresql.primary.podSecurityContext.supplementalGroups[0]=$(HOST_GID)' \
		--set-string postgresql.storageIdentity="$$($(DATABASE_STORAGE) identity --database airflow)" \
		--wait --timeout 10m
	$(KUBECTL) -n $(NAMESPACE) rollout status deployment/airflow-api-server --timeout=10m
	$(MAKE) airflow-operator-rollout
	$(MAKE) airflow-connections-import

chat:
	@if [ -n "$(CHAT_VALUES)" ]; then test -f "$(CHAT_VALUES)" || { echo "CHAT_VALUES file not found: $(CHAT_VALUES)"; exit 1; }; fi
	helm lint $(CHAT_CHART) --strict --namespace $(POSTGRESQL_NAMESPACE) $(CHAT_BOOTSTRAP_FLAGS) || { \
		echo "Check Chat values. make chat requires the default database URL, Secret and keys." >&2; \
		echo "For manual Helm setup see garmin-chat/docs/setup.md." >&2; exit 1; }
	$(MAKE) postgres-ready
	KUBE_CONTEXT="$(CONTEXT)" python3 infrastructure/scripts/configure_postgresql_roles.py --chat --file "$(CREDENTIALS_FILE)"
	$(MAKE) kind-load-chat-images
	$(HELM) upgrade --install $(CHAT_RELEASE) $(CHAT_CHART) \
		--namespace $(POSTGRESQL_NAMESPACE) --reset-values $(CHAT_BOOTSTRAP_FLAGS) \
		--set-string frontend.image=$(CHAT_FRONTEND_IMAGE) --set-string backend.image=$(CHAT_BACKEND_IMAGE) \
		--set-string buildId="$$(python3 -c 'import uuid; print(uuid.uuid4())')" \
		--wait --wait-for-jobs --timeout 30m

# LIFECYCLE — only existing workloads, no builds or upgrades.
destroy:
	@$(DATABASE_STORAGE) check-destroy --cluster "$(CLUSTER)" --context "$(CONTEXT)" || exit 1; \
	echo "Delete kind cluster $(CLUSTER), all workloads, Secrets, PVCs, Airflow logs and cached Ollama models."; \
	echo "Keep host PostgreSQL directories, DAGs, raw archives and config/credentials.local.json."; \
	printf 'Type $(CLUSTER) to confirm: '; \
	read -r answer && test "$$answer" = "$(CLUSTER)" || { echo "Cancelled"; exit 1; }; \
	kind delete cluster --name "$(CLUSTER)"

restart-chat:
	$(call restart,$(POSTGRESQL_NAMESPACE),$(CHAT_WORKLOADS))

restart-airflow:
	$(call restart,$(NAMESPACE),$(AIRFLOW_WORKLOADS))

restart-postgres:
	@echo "Warning: analytics PostgreSQL connections will be interrupted."
	$(call restart,$(POSTGRESQL_NAMESPACE),$(POSTGRESQL_WORKLOAD))
	$(POSTGRESQL_VERIFY_HOST)

# Infrastructure and diagnostics
.PHONY: cluster-status infra-validate infra-status infra-resources database-storage-check auth-policy-verify
cluster-status:
	@kind get clusters | grep -qx $(CLUSTER) || { echo "cluster $(CLUSTER) not found"; exit 1; }
	$(KUBECTL) get nodes -o wide

infra-status:
	$(KUBECTL) get namespaces
	$(HELM) list --all-namespaces
	$(KUBECTL) get pods --all-namespaces

infra-resources:
	$(KUBECTL) get nodes -o 'custom-columns=NAME:.metadata.name,CPU_CAPACITY:.status.capacity.cpu,CPU_ALLOCATABLE:.status.allocatable.cpu,MEMORY_CAPACITY:.status.capacity.memory,MEMORY_ALLOCATABLE:.status.allocatable.memory'
	@node_resources=$$($(KUBECTL) describe nodes) || exit $$?; \
		printf '%s\n' "$$node_resources" | sed -n '/^Name:/p; /^Non-terminated Pods:/,/^Events:/p'
	@if $(KUBECTL) top nodes; then \
		$(KUBECTL) top pods --all-namespaces --sort-by=memory; \
	else \
		echo "Live usage unavailable; kubectl top needs a working Metrics Server."; \
	fi

infra-validate:
	kubectl kustomize infrastructure/kubernetes/overlays/local > /dev/null
	kubectl kustomize infrastructure/kubernetes/postgresql > /dev/null
	helm template $(POSTGRESQL_RELEASE) $(POSTGRESQL_CHART) --version $(POSTGRESQL_CHART_VERSION) \
		-n $(POSTGRESQL_NAMESPACE) -f $(POSTGRESQL_VALUES) \
		$(POSTGRESQL_STORAGE_USER) \
		--set-string storageIdentity=render-only > /dev/null
	helm template airflow $(AIRFLOW_CHART) -n $(NAMESPACE) \
		-f infrastructure/helm/airflow/values.yaml \
		--set-string garminRawDataGid=$(HOST_GID) $(AIRFLOW_RAW_GROUP) \
		$(AIRFLOW_POSTGRESQL_STORAGE_USER) \
		--set-string postgresql.storageIdentity=render-only > /dev/null
	@echo "manifests are valid"

database-storage-check:
	$(STORAGE_CHECK)

auth-policy-verify:
	KUBE_CONTEXT="$(CONTEXT)" python3 infrastructure/scripts/verify_garmin_auth_admission.py

# Analytics PostgreSQL maintenance
.PHONY: postgresql-status postgresql-rollback postgresql-verify postgresql-roles postgresql-password \
        postgresql-loader-password postgresql-schema-manager-password analytics-credentials-check
analytics-credentials-check:
	$(CREDENTIALS) check --scope analytics

postgresql-roles:
	KUBE_CONTEXT="$(CONTEXT)" python3 infrastructure/scripts/configure_postgresql_roles.py \
		--file "$(CREDENTIALS_FILE)"

# Read-only, independent of the host-port preflight; never generates/rotates credentials.
postgresql-password:
	@$(KUBECTL) -n $(POSTGRESQL_NAMESPACE) get secret garmin-postgresql -o json | \
		python3 -c 'import base64,json,sys; print(base64.b64decode(json.load(sys.stdin)["data"]["password"], validate=True).decode())'

postgresql-loader-password:
	$(KUBECTL) -n $(POSTGRESQL_NAMESPACE) exec -it statefulset/$(POSTGRESQL_RELEASE) -c postgresql -- \
		sh -ec 'export PGPASSWORD="$$(cat "$$POSTGRES_PASSWORD_FILE")"; \
		exec psql -X -h 127.0.0.1 -U "$$POSTGRES_USER" -d "$$POSTGRES_DB" -c "\password garmin_loader"'

postgresql-schema-manager-password:
	$(KUBECTL) -n $(POSTGRESQL_NAMESPACE) exec -it statefulset/$(POSTGRESQL_RELEASE) -c postgresql -- \
		sh -ec 'export PGPASSWORD="$$(cat "$$POSTGRES_PASSWORD_FILE")"; \
		exec psql -X -h 127.0.0.1 -U "$$POSTGRES_USER" -d "$$POSTGRES_DB" -c "\password garmin_schema_manager"'

postgresql-rollback:
	$(HELM) rollback $(POSTGRESQL_RELEASE) $(POSTGRESQL_REVISION) \
		--namespace $(POSTGRESQL_NAMESPACE) --wait --timeout 5m

postgresql-status:
	$(HELM) history $(POSTGRESQL_RELEASE) -n $(POSTGRESQL_NAMESPACE)
	$(KUBECTL) -n $(POSTGRESQL_NAMESPACE) get statefulset,service,pods,pvc

postgresql-verify:
	$(KUBECTL) -n $(POSTGRESQL_NAMESPACE) exec -i statefulset/$(POSTGRESQL_RELEASE) -c postgresql -- \
		sh -ec 'export PGPASSWORD="$$(cat "$$POSTGRES_PASSWORD_FILE")"; \
		exec psql -X -h 127.0.0.1 -U "$$POSTGRES_USER" -d "$$POSTGRES_DB" -v ON_ERROR_STOP=1' \
		< infrastructure/postgresql/verify_roles.sql
	KUBE_CONTEXT="$(CONTEXT)" POSTGRESQL_CHART="$(POSTGRESQL_CHART)" \
		POSTGRESQL_CHART_VERSION="$(POSTGRESQL_CHART_VERSION)" \
		python3 infrastructure/scripts/verify_postgresql_persistence.py

# Airflow operations and DAGs
.PHONY: airflow-credentials-check airflow-operator-rollout infra-down airflow-connections-import \
        airflow-ui airflow-password airflow-logs airflow-dag-reset test-infra
airflow-credentials-check:
	$(CREDENTIALS) check --scope airflow

airflow-operator-rollout:
	$(call restart,$(NAMESPACE),$(AIRFLOW_OPERATORS))

infra-down:
	$(HELM) uninstall airflow --namespace $(NAMESPACE)

airflow-connections-import:
	KUBE_CONTEXT="$(CONTEXT)" python3 infrastructure/scripts/import_airflow_connections.py "$(AIRFLOW_CONNECTIONS_FILE)" \
		--credentials-file "$(CREDENTIALS_FILE)"

airflow-ui:
	@echo "$(AIRFLOW_URL)  (user: admin, password: make airflow-password)"
	@open $(AIRFLOW_URL) 2>/dev/null || true

airflow-password:
	@$(KUBECTL) -n $(NAMESPACE) get secret airflow-simple-auth \
		-o jsonpath='{.data.passwords\.json}' | base64 -d | \
		python3 -c 'import json,sys; print(json.load(sys.stdin)["admin"])'

airflow-logs:
	$(KUBECTL) -n $(NAMESPACE) logs -f --tail=200 airflow-scheduler-0 -c scheduler

airflow-dag-reset:
	$(KUBECTL) -n $(NAMESPACE) exec -it deployment/airflow-api-server -c api-server -- \
		airflow dags delete "$(DAG_ID)"

test-infra:
	@echo "Waiting for kubernetes_hello DAG discovery..."
	@found=0; for i in $$(seq 1 24); do \
		if $(SCHEDULER_EXEC) airflow dags list -o json 2>/dev/null | \
			python3 -c 'import json,sys; sys.exit(0 if any(d["dag_id"] == "kubernetes_hello" for d in json.load(sys.stdin)) else 1)' 2>/dev/null; then \
			found=1; break; \
		fi; \
		sleep 5; \
	done; [ "$$found" -eq 1 ] || { echo "Timed out waiting for DAG discovery"; exit 1; }
	@$(SCHEDULER_EXEC) airflow dags unpause kubernetes_hello >/dev/null
	@run_id=$$(python3 -c 'import uuid; print("smoke__" + uuid.uuid4().hex)'); \
		$(SCHEDULER_EXEC) airflow dags trigger kubernetes_hello --run-id "$$run_id" >/dev/null || exit 1; \
		echo "Triggered kubernetes_hello, waiting for result..."; \
		for i in $$(seq 1 30); do \
			s=$$($(SCHEDULER_EXEC) airflow dags list-runs kubernetes_hello -o json 2>/dev/null | \
				python3 -c 'import json,sys; print(next((r["state"] for r in json.load(sys.stdin) if r["run_id"] == sys.argv[1]), "pending"))' "$$run_id"); \
			echo "state: $$s"; \
			[ "$$s" = success ] && exit 0; [ "$$s" = failed ] && exit 1; sleep 10; \
		done; echo "timed out"; exit 1

# Java, Docker and kind images
.PHONY: java-verify java-package-ingestion docker-build docker-build-summary docker-build-sleep \
        kind-load-ingestion-java-images kind-load-ingestion-java-summary-image kind-load-ingestion-java-sleep-image \
        airflow-image kind-load-airflow-image auth-image kind-load-auth-image chat-images kind-load-chat-images
java-verify:
	docker run --rm -v "$(PWD)/garmin-integration:/workspace" -w /workspace \
		$(JAVA_MAVEN_IMAGE) mvn -B -ntp clean verify

java-package-ingestion:
	docker run --rm -v "$(PWD)/garmin-integration:/workspace" -w /workspace \
		$(JAVA_MAVEN_IMAGE) mvn -B -ntp -pl garmin-data-ingestion/java -am package

docker-build: docker-build-summary docker-build-sleep

docker-build-summary:
	docker build -f garmin-integration/garmin-data-ingestion/Dockerfile \
		-t garmin-daily-summary:local .

docker-build-sleep:
	docker build -f garmin-integration/garmin-data-ingestion/Dockerfile \
		-t garmin-sleep:local .

kind-load-ingestion-java-summary-image: docker-build-summary
	kind load docker-image garmin-daily-summary:local --name $(CLUSTER)

kind-load-ingestion-java-sleep-image: docker-build-sleep
	kind load docker-image garmin-sleep:local --name $(CLUSTER)

kind-load-ingestion-java-images: kind-load-ingestion-java-summary-image kind-load-ingestion-java-sleep-image

airflow-image:
	docker build -f airflow/Dockerfile -t garmin-airflow:local .

kind-load-airflow-image: airflow-image
	kind load docker-image garmin-airflow:local --name $(CLUSTER)

auth-image:
	docker build -f garmin-integration/garmin-auth/Dockerfile -t garmin-auth:local .

kind-load-auth-image: auth-image
	kind load docker-image garmin-auth:local --name $(CLUSTER)

chat-images:
	docker build -f garmin-chat/frontend/Dockerfile -t $(CHAT_FRONTEND_IMAGE) .
	docker build -f garmin-chat/backend/Dockerfile -t $(CHAT_BACKEND_IMAGE) .

kind-load-chat-images: chat-images
	kind load docker-image $(CHAT_FRONTEND_IMAGE) $(CHAT_BACKEND_IMAGE) --name $(CLUSTER)

# Chat development and AI evaluation
.PHONY: chat-ui chat-sample-data chat-validate
chat-sample-data: postgres-ready
	KUBE_CONTEXT="$(CONTEXT)" python3 infrastructure/scripts/chat_sample_data.py

chat-ui:
	@port="$(CHAT_PORT)"; \
	if [ "$(origin CHAT_PORT)" = file ] && lsof -nP -iTCP:"$$port" -sTCP:LISTEN >/dev/null 2>&1; then \
		echo "Port $$port is in use. Open the URL shown on the 'Forwarding from' line."; \
		port=; \
	else \
		echo "Open http://127.0.0.1:$$port once forwarding starts."; \
	fi; \
	echo "Keep this terminal open. Ctrl+C stops forwarding while the chat Pods stay running."; \
	exec $(KUBECTL) -n $(POSTGRESQL_NAMESPACE) port-forward --address 127.0.0.1 \
		service/$(CHAT_RELEASE)-frontend "$$port:80"

# Reusable AI evaluations. No model/DB access in offline checks.
.PHONY: chat-eval-test chat-eval-component-test chat-eval-build chat-eval-list chat-eval-model chat-eval-application
chat-eval-test:
	$(EVAL_MAVEN) test

chat-eval-component-test:
	$(CHAT_MAVEN) verify

chat-eval-build:
	$(EVAL_MAVEN) -DskipTests package

chat-eval-list: chat-eval-build
	$(EVAL_CLI) list

chat-eval-model:
	@test -n "$(EVAL_OUTPUT)" || { echo "Set EVAL_OUTPUT=data/evaluations/NEW-RUN-NAME; existing runs are never overwritten"; exit 1; }
	$(MAKE) chat-eval-build
	$(EVAL_CLI) run --mode model \
		--ollama-url "$(EVAL_OLLAMA_URL)" --model "$(EVAL_MODEL)" \
		--stage "$(EVAL_STAGE)" --split "$(EVAL_SPLIT)" --repetitions "$(EVAL_REPETITIONS)" \
		--temperature "$(EVAL_TEMPERATURE)" --num-ctx "$(EVAL_NUM_CTX)" \
		--num-predict "$(EVAL_NUM_PREDICT)" --num-gpu "$(EVAL_NUM_GPU)" \
		--timeout "$(EVAL_TIMEOUT)" --output "$(EVAL_OUTPUT)"

chat-eval-application:
	@test -n "$(EVAL_OUTPUT)" || { echo "Set EVAL_OUTPUT=data/evaluations/NEW-RUN-NAME; existing runs are never overwritten"; exit 1; }
	@test "$(EVAL_SYNTHETIC_DATABASE)" = yes && test -n "$(EVAL_DEPLOYMENT_ID)" || { echo "Use an isolated synthetic deployment; set EVAL_SYNTHETIC_DATABASE=yes and EVAL_DEPLOYMENT_ID"; exit 1; }
	$(MAKE) chat-eval-build
	$(EVAL_CLI) run --mode application \
		--synthetic-database --deployment-id "$(EVAL_DEPLOYMENT_ID)" \
		--application-url "$(EVAL_APPLICATION_URL)" --split "$(EVAL_SPLIT)" --repetitions "$(EVAL_REPETITIONS)" \
		--timeout "$(EVAL_TIMEOUT)" --output "$(EVAL_OUTPUT)"

chat-validate:
	helm lint $(CHAT_CHART) --strict --namespace $(POSTGRESQL_NAMESPACE)
	python3 -m unittest discover -s garmin-chat/tests -v

# Chat suites use Surefire for unit tests and Failsafe for integration tests.
.PHONY: chat-unit-test chat-integration-test
chat-unit-test:
	$(CHAT_MAVEN) test

chat-integration-test:
	$(CHAT_MAVEN) -Dchat.skipUnitTests=true verify

# Git-tracked input avoids generated/vendor documentation in local working trees.
.PHONY: docs-check
docs-check:
	git ls-files -z '*.md' | xargs -0 lychee --offline --include-fragments --no-progress

# Internal prerequisites and helpers
.PHONY: prepare-garmin-raw-data prepare-database-storage cluster-ready postgres-ready create-kind
create-kind: prepare-database-storage prepare-garmin-raw-data
	kind create cluster --name "$(CLUSTER)" --config "$(KIND_CONFIG)"

cluster-ready:
	@test "$(CONTEXT)" = "kind-$(CLUSTER)" || { echo "Expected context kind-$(CLUSTER)"; exit 1; }
	$(KUBECTL) wait --for=condition=Ready node/$(CLUSTER)-control-plane --timeout=60s || \
		{ echo "Check Docker and the kind context, then run make kuber"; exit 1; }

postgres-ready: cluster-ready
	$(KUBECTL) -n $(POSTGRESQL_NAMESPACE) rollout status $(POSTGRESQL_WORKLOAD) --timeout=60s || \
		{ echo "Run make postgres and check make postgresql-status"; exit 1; }
	$(POSTGRESQL_VERIFY_HOST)

prepare-garmin-raw-data:
	@mkdir -p data/raw/garmin
	@find data/raw/garmin -type d -exec chgrp $(HOST_GID) {} + -exec chmod 2770 {} +

prepare-database-storage:
	$(DATABASE_STORAGE) prepare

# Check the complete set before touching any member.
define restart
	$(KUBECTL) -n $(1) get $(2) -o name || { echo "Check that all $(1) workloads above are deployed"; exit 1; }
	$(KUBECTL) -n $(1) rollout restart $(2)
	@for workload in $(2); do \
		$(KUBECTL) -n $(1) rollout status "$$workload" --timeout=10m || exit 1; \
	done
endef
