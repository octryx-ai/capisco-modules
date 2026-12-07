# Capisco modules

Ready-made integrations for [Capisco](https://github.com/octryx-ai/capisco), shipped separately from the core.

The Capisco core is an empty framework: it brings the App Builder, workflows, data access, administration and the
generic REST connector, but no integration with a particular product. Those are **modules** - plain jars built only
against the Capisco module API (`ai.octryx:capisco-module-api`). A module never sees core classes; the core finds it
on its class path and registers what it contributes.

| Module | Jar | What it adds |
| --- | --- | --- |
| `prometheus/` | `capisco-connector-prometheus-<version>.jar` | Connector type `prometheus`: PromQL stores (Prometheus and compatible) as a read-only data source with the operations `instant`, `table` and `range`, tenant-filtered on every call |
| `mail/` | `capisco-mail-<version>.jar` | Mail: IMAP mailboxes (TLS, password or OAuth 2.0 for Microsoft 365 and Google), threading into conversations with a review queue, SMTP profiles, identities and signatures, the trigger "Mail received" and the node "Send mail". See [mail/README.md](mail/README.md) |

## Status: v0.0.3 (builds against Capisco v0.0.4, Java 25)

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
   type `prometheus` on it; switch on the operations you need. Pages then bind them as data providers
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
