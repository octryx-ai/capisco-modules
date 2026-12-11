# Capisco modules

Ready-made integrations for [Capisco](https://github.com/octryx-ai/capisco), shipped separately from the core.

The Capisco core is an empty framework: it brings the App Builder, workflows, data access, administration and the
generic REST connector, but no integration with a particular product. Those are **modules** - plain jars built only
against the Capisco module API (`ai.octryx:capisco-module-api`). A module never sees core classes; the core finds it
on its class path and registers what it contributes.

| Module | Jar | What it adds |
| --- | --- | --- |
| `prometheus/` | `capisco-connector-prometheus-<version>.jar` | Connector type `prometheus`: PromQL stores (Prometheus and compatible) as a read-only data source with the operations `instant`, `table` and `range`, tenant-filtered on every call, and as a source of the time series widgets |
| `loki/` | `capisco-connector-loki-<version>.jar` | Connector type `loki`: Loki over its HTTP API as a source of the log widgets (lines, facets, volume, context), tenant-separated by a stream label or by org ids; operation `labels` |
| `tempo/` | `capisco-connector-tempo-<version>.jar` | Connector type `tempo`: Tempo over its HTTP API as a source of the trace widgets (TraceQL search, one trace), tenant-separated by a resource attribute or by org ids; operation `services` |
| `search/` | `capisco-connector-search-<version>.jar` | Connector type `search`: Elasticsearch or OpenSearch over the search API as a source of the log widgets, with a tenant filter in every search; operation `indices` |
| `jupyterhub/` | `capisco-connector-jupyterhub-<version>.jar` | Connector type `jupyterhub`: notebook servers over the hub API with a service token; operations `servers` (state, profile, pod, activity), `mine` (the caller's server), `start` (with a profile; creates the hub user), `stop` and `open` (starts the caller's server with a profile - restarting it when the profile differs - and answers a one-time sign-in address for embedding JupyterLab) |
| `airflow/` | `capisco-connector-airflow-<version>.jar` | Connector type `airflow`: Apache Airflow 3 over the REST API v2 with a bearer token; operations `dags`, `runs`, `tasks` (with the worker pod), `dag-details`, `dag-source`, `import-errors`, `health` (runs, failures and failing-since per pipeline), `trigger` (with a JSON configuration) and `set-active` |
| `mlflow/` | `capisco-connector-mlflow-<version>.jar` | Connector type `mlflow`: experiments, runs (metrics, parameters, metric history, artifacts), registered models and versions with the metrics of their run and a release record, `promote` (move an alias) and `set-tags` |
| `iceberg/` | `capisco-connector-iceberg-<version>.jar` | Connector type `iceberg`: an Iceberg REST catalog as a data catalog - tables with description, owner, layer, personal data, quality checks and freshness (table properties), columns, snapshots, and `describe` |
| `kubernetes/` | `capisco-connector-kubernetes-<version>.jar` | Connector type `kubernetes`, read only: nodes (pool, instance, requested against allocatable CPU and memory) and node pools with the limits of Karpenter NodePools |
| `mail/` | `capisco-mail-<version>.jar` | Mail: IMAP mailboxes (TLS, password or OAuth 2.0 for Microsoft 365 and Google), threading into conversations with a review queue, SMTP profiles, identities and signatures, the trigger "Mail received" and the node "Send mail". See [mail/README.md](mail/README.md) |
| `rule-manager/` | `capisco-rule-manager-<version>.jar` | Generic Rule Management app and REST/runtime API: two-layer template catalogues with multi-tenant SQL discovery, tenant-scoped rule sets, drafts, four-eyes approvals, wildcard value lists (`EXACT` / `EXACT_IGNORE_CASE` / `WILDCARD`), single-record debugger, registered sample events, replay/telemetry, quality analysis, and runtime snapshots |

## Status: v0.0.6 (builds against Capisco v0.0.7, Java 25)

Early and changing, like the core: expect breaking changes of the module API until it is published.

## Build

You need Java 25. For now the module API comes from a checkout of the Capisco core **next to this repository**
(`../capisco`), through a Gradle composite build:

```bash
git clone https://github.com/octryx-ai/capisco.git
git clone https://github.com/octryx-ai/capisco-modules.git
cd capisco-modules
./gradlew build
```

CI checks out the core at the ref in the repository variable `CAPISCO_CORE_REF` (a release tag or branch; default
`main`), so a module release can be pinned to the core release it was built against.

`./gradlew build` compiles every module, runs its unit tests and the **integration check**
(`integration/`): the module jars on the class path of the real core, discovered by the core's own discovery. The
connector check reads through the core's connector registry; the mail check runs the core's conversation, outbox,
inbound and record services on an in-memory database against a local GreenMail server.

Where the module API comes from:

| `-Pcapisco.api=` | Source | Notes |
| --- | --- | --- |
| `composite` (default) | the core checkout at `-Pcapisco.core=<path>` (default `../capisco`) | also runs the integration check |
| `mavenLocal` | your local Maven repository | publish the API first: `cd <core>/backend && ./gradlew :capisco-module-api:publishToMavenLocal`; integration check skipped |
| `repository` | Maven Central (`ai.octryx:capisco-module-api:<capiscoApiVersion>`) | once the API is published; integration check skipped |

The API version for `mavenLocal`/`repository` is `capiscoApiVersion` in `gradle.properties`.

## Install a module into Capisco

1. Build it (`./gradlew :prometheus:build`) or take the jar from a release. The jar is in `prometheus/build/libs/`.
2. Put it on Capisco's class path:
   - **development** - start the backend with the folder of module jars:
     `cd <core>/backend && ./gradlew bootRun -PmodulesDir=<this repo>/prometheus/build/libs`
   - **a built Capisco** - put the jar into a plugins folder and start with
     `java -Dloader.path=plugins/ -jar capisco-<version>.jar` (the boot jar starts with Spring Boot's
     `PropertiesLauncher`); in a container image, copy it to that folder.
3. Start Capisco. The log says `Connector type 'prometheus' registered by module provider ...`.
4. Under **Administration → Integrations**, create a service connection to the store and register a connector of
   type `prometheus` (or `loki`, `tempo`, `search`) on it; switch on the operations you need. Pages then bind them as data providers
   `connector.<name>.<instant|table|range>`.

A module that fails to load is logged and left out; it never stops Capisco.

### Settings of the Prometheus connector

Below `app.connectors.prometheus.` (environment variables `APP_CONNECTORS_PROMETHEUS_...`):

| Setting | Default | Meaning |
| --- | --- | --- |
| `max-series` | 200 | most series one answer may have |
| `max-points` | 1500 | most points per series (the step is raised to stay below) |
| `query-timeout-s` | 8 | query timeout passed to the store |
| `cache-ms` | 10000 | identical reads within this time share one answer (per tenant scope) |
| `tenant-label` | `tenant` | label that carries the tenant's data id in the store's series |
| `tenant-metrics` | none | metrics a tenant-scoped user may read (exact names, or a prefix ending in `*`); empty = such users read nothing |
| `labels` | `job, instance, service, status, method, code, le, quantile, pod, alertname, alertstate, severity` | label names that may leave the connector (at most 50; the tenant label is always kept); every other label is dropped |

**Tenant separation is enforced by query rewriting** and works with plain Prometheus: for a user restricted to
tenants, the connector writes `tenant="<id>"` (several tenants: `tenant=~"^(a|b)$"`) into every series selector of
the PromQL before it is sent - inside functions, aggregations, binary operations and subqueries, also for
`{__name__=~...}` selectors. A tenant matcher already in the query is kept and AND-ed, so it can only narrow. A query
the connector cannot rewrite with certainty (MetricsQL `WITH` templates, `$variables`, `or` inside label sets,
unknown syntax) is refused for such users (`notTenantSafe`), as is a user without any tenant. Administrators
(unrestricted) and Capisco's own scheduled reads are sent unchanged. The same matcher also goes out as
`extra_filters[]` for stores and proxies that honour it (VictoriaMetrics, label proxies); it is not relied on. The
series must carry the tenant's data id in the tenant label.

As a source of the time series widgets (`connector:<name>` in a `telemetry.metrics` page query) the connector writes
the PromQL itself: `<avg|sum|min|max> by (service, ...) (<metric>{filters})`, or `sum by (...) (rate(...))` for the
aggregation `rate`, with the same tenant matcher and metric list. `service-label` (default `service`) names the label
that holds the service; it must be one of `labels`. Filters work only on `labels`, never on the tenant label.

## Telemetry sources

The modules `loki`, `tempo` and `search` feed Capisco's log and trace widgets (see the core's
[docs/telemetry.md](https://github.com/octryx-ai/capisco/blob/main/docs/telemetry.md)). Register a target of the
type on a service connection, then name it in a page query as `connector:<name>`. They read only over the store's
HTTP API (Loki and Tempo are AGPL; nothing of them is linked or shipped). The query is always written by the
connector from the widget's filters, with quoted values and checked names; readers never send LogQL, TraceQL or
query DSL themselves. A user without a tenant reads nothing.

### Settings of the Loki connector

Below `app.connectors.loki.`:

| Setting | Default | Meaning |
| --- | --- | --- |
| `tenant-mode` | `label` | `label`: every stream selector gets the tenant label; `org-id`: the tenants go as `X-Scope-OrgID` (`a\|b` for several, Loki's multi-tenant queries must be on) |
| `tenant-label` | `tenant` | stream label with the tenant's data id (mode `label`); streams of other tenants in an answer are dropped |
| `org-ids` | none | mode `org-id`: the org ids an unrestricted reader (administrator) sees; empty = such readers are refused |
| `service-label`, `severity-label`, `host-label` | `service_name`, `detected_level`, `host` | labels of the widget fields service, severity and host |
| `stream-labels` | `service_name, detected_level, host, namespace, job` | labels that go into the stream selector; other fields filter after it (`\| label="value"`, also structured metadata) |

### Settings of the Tempo connector

Below `app.connectors.tempo.`:

| Setting | Default | Meaning |
| --- | --- | --- |
| `tenant-mode` | `attribute` | `attribute`: every TraceQL search gets `resource.<attribute> = "<tenant>"`, and a fetched trace is shown only when all its spans name a visible tenant; `org-id`: `X-Scope-OrgID` as for Loki |
| `tenant-attribute` | `tenant.id` | resource attribute with the tenant's data id |
| `org-ids` | none | as for Loki |

The trace list filters on the root span (`trace:rootService`, `trace:rootName`, `trace:duration`) and marks traces
with an error span through a second search. Service edges and rates are not read from Tempo; take them from the
service graph metrics of Tempo's metrics generator through the Prometheus connector, or from a ClickHouse dataset.

### Settings of the search connector

Below `app.connectors.search.` (Elasticsearch 7/8 and OpenSearch 1/2):

| Setting | Default | Meaning |
| --- | --- | --- |
| `index` | `logs-*` | index pattern searched (letters, digits, `*`, `.`, `_`, `-`, `,`) |
| `field.time`, `field.body`, `field.severity`, `field.service`, `field.host`, `field.trace-id`, `field.span-id` | `@timestamp`, `message`, `log.level`, `service.name`, `host.name`, `trace.id`, `span.id` | ECS field names; set them for another layout |
| `field.tenant` | `tenant.id` | keyword field with the tenant's data id; every search gets a `terms` filter on it, and hits of other tenants are dropped |
| `attribute-prefix`, `resource-prefix` | `labels.`, none | where `attr.<key>` and `resource.<key>` fields live |

Facets and the volume chart use terms and date histogram aggregations, so facet fields must be keyword fields.

## Platform services

The connectors `jupyterhub`, `airflow`, `mlflow`, `iceberg` and `kubernetes` are what the
[Capisco data platform](https://github.com/octryx-ai/capisco-dataplatform) wires up: Capisco embeds JupyterLab, starts
pipeline runs, trains and releases models, describes tables and shows the cluster's capacity, and the log widgets show
the pods they run in.

### Settings of the JupyterHub connector

Below `app.connectors.jupyterhub.`:

| Setting | Default | Meaning |
| --- | --- | --- |
| `profiles` | none (any slug) | the profile slugs `start` and `open` accept, e.g. `small,large,gpu`; shown as choices |
| `public-path` | `/hub` path of the base address | where the browser reaches the hub (the same address as Capisco, so JupyterLab can be embedded) |
| `open-profile` | first profile | the profile `open` starts when none is chosen |

The target's base address is the hub (`http://hub:8081`), the login a token of a hub service with the scopes
`admin:users`, `admin:servers`, `admin:server_state`, `list:users`, `read:users` and `read:servers`
(`admin:server_state` gives the pod name). Who may start or stop whose server is decided by the target's write roles.

### Settings of the Airflow connector

None. The target's base address is the API server (`http://airflow-api-server:8080`), the login a bearer token
from `POST /auth/token` in a file (`BEARER_FILE`) that a job refreshes before it expires; the connector reads the
file on every call. `trigger` sends `logical_date: null`, so a run starts now; `conf` must be a JSON object.

### Settings of the MLflow, Iceberg and Kubernetes connectors

| Setting | Default | Meaning |
| --- | --- | --- |
| `mlflow.primary-metric` | `auc` | the metric shown as its own column of runs and versions |
| `mlflow.base-path` | empty | when MLflow serves below a prefix (`--static-prefix`) |
| `iceberg.warehouse` | `lakehouse` | the warehouse of the REST catalog to read |
| `kubernetes.pool-label` | `capisco.octryx.ai/pool` | the node label naming a node's pool; nodes without it count as `system` |

The Kubernetes connector reaches the API server (`https://kubernetes.default.svc`) with the pod's service account token
(`BEARER_FILE`); the account needs `get`/`list` on nodes and pods, and on `karpenter.sh` nodepools when Karpenter runs.

## Write a module

- Depend on `ai.octryx:capisco-module-api` as `compileOnly` - Capisco provides it at runtime; never bundle it.
- **Connector types:** implement `Connector` and its `ConnectorOperation`s, and a `ConnectorProvider` that builds
  them from the `ConnectorHost` (tenant scope, tenant directory, settings below `app.connectors.<type>.`). Name the
  provider in `META-INF/services/ai.octryx.capisco.moduleapi.connector.ConnectorProvider`. The contract is described
  in the API's package `ai.octryx.capisco.moduleapi.connector`.
- **Texts** are English, or i18n keys an operator translates in Capisco's translation store - no per-language
  fields.
- Reach a target only through `ConnectorTarget.send(...)`: the host owns the address policy, the login, redirects,
  time and size limits.
- Fail closed: when the module cannot tell what a caller may see, it refuses.
- Keep the jar free of other libraries where you can (the Prometheus module reads JSON with a small reader of its
  own); a library the host also has can clash with the host's version.

## License

Apache License 2.0 - see [LICENSE](LICENSE) and [NOTICE](NOTICE).
