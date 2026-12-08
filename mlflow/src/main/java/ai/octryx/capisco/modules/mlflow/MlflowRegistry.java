package ai.octryx.capisco.modules.mlflow;

import ai.octryx.capisco.moduleapi.connector.*;

import java.util.*;

import static ai.octryx.capisco.modules.mlflow.MlflowConnector.*;

/** The model registry: models with their production version, versions with the run behind each, moving an alias. */
final class MlflowRegistry {

    private MlflowRegistry() {}

    static List<ConnectorOperation> operations(MlflowConnector m) {
        return List.of(
                read("models", "Registered models", List.of(p("model", false, "Only this model")), List.of(
                        c("model", ColumnType.string, "Model"), c("description", ColumnType.string, "Description"),
                        c("productionVersion", ColumnType.string, "Production version"),
                        c("latestVersion", ColumnType.string, "Latest version"), c("aliases", ColumnType.string, "Aliases"),
                        c("updated", ColumnType.timestamp, "Updated"),
                        c("experiment", ColumnType.string, "Experiment"), c("pipeline", ColumnType.string, "Training pipeline")),
                        call -> models(m, call)),
                read("versions", "Versions of a model", List.of(p("model", true, "Model")), List.of(
                        c("model", ColumnType.string, "Model"), c("version", ColumnType.string, "Version"),
                        c("aliases", ColumnType.string, "Aliases"), c("description", ColumnType.string, "Description"),
                        c("status", ColumnType.string, "Status"), c("run", ColumnType.string, "Run"),
                        c("primary", ColumnType.number, "Primary metric"), c("metrics", ColumnType.string, "Metrics"),
                        c("created", ColumnType.timestamp, "Created"),
                        c("releasedAt", ColumnType.timestamp, "Released"), c("requestedBy", ColumnType.string, "Requested by"),
                        c("approvedBy", ColumnType.string, "Approved by"), c("reason", ColumnType.string, "Reason"),
                        c("verification", ColumnType.string, "Verification"), c("verificationError", ColumnType.string, "Verification error")),
                        call -> versions(m, call)),
                new Promote(m), new SetTags(m));
    }

    private static Map<String, String> aliasesByVersion(Json model) {
        var out = new TreeMap<String, String>();
        for (Json a : model.path("aliases")) {
            out.merge(a.path("version").asText(""), a.path("alias").asText(""), (x, y) -> x + ", " + y);
        }
        return out;
    }

    private static ConnectorRows models(MlflowConnector m, ConnectorCall call) {
        String only = param(call, "model", NAME, false);
        Json answer = m.call(call.target(), "GET", "/registered-models/search?max_results=" + Math.min(call.limit() + 1, 1000)
                + (only.isEmpty() ? "" : "&filter=" + enc("name='" + only + "'")), null);
        var rows = new ArrayList<Map<String, Object>>();
        for (Json r : answer.path("registered_models")) {
            var row = new LinkedHashMap<String, Object>();
            String production = "";
            var all = new StringJoiner(", ");
            for (Json a : r.path("aliases")) {
                all.add(a.path("alias").asText("") + " → " + a.path("version").asText(""));
                if ("production".equals(a.path("alias").asText(""))) production = a.path("version").asText("");
            }
            String latest = "";
            for (Json v : r.path("latest_versions")) {
                String version = v.path("version").asText("");
                if (latest.isEmpty() || Long.parseLong(version) > Long.parseLong(latest)) latest = version;
            }
            row.put("model", r.path("name").asText(""));
            row.put("description", r.path("description").asText(""));
            row.put("productionVersion", production.isEmpty() ? null : production);
            row.put("latestVersion", latest);
            row.put("aliases", all.toString());
            row.put("updated", time(r.path("last_updated_timestamp")));
            // set by the training code: the experiment that trains the model and the pipeline that starts it
            Map<String, String> tags = pairs(r.path("tags"));
            row.put("experiment", tags.getOrDefault("capisco.experiment", r.path("name").asText("")));
            row.put("pipeline", tags.getOrDefault("capisco.pipeline", ""));
            rows.add(row);
        }
        return MlflowConnector.rows(rows, call.limit(), "MLflow registered models");
    }

    private static ConnectorRows versions(MlflowConnector m, ConnectorCall call) {
        String model = param(call, "model", NAME, true);
        Map<String, String> aliases = aliasesByVersion(
                m.call(call.target(), "GET", "/registered-models/get?name=" + enc(model), null).path("registered_model"));
        Json answer = m.call(call.target(), "GET", "/model-versions/search?filter=" + enc("name='" + model + "'")
                + "&max_results=" + Math.min(call.limit() + 1, 200) + "&order_by=" + enc("version_number DESC"), null);
        var rows = new ArrayList<Map<String, Object>>();
        for (Json v : answer.path("model_versions")) {
            String run = v.path("run_id").asText("");
            Map<String, String> metrics = Map.of();
            if (RUN.matcher(run).matches()) {
                metrics = pairs(m.call(call.target(), "GET", "/runs/get?run_id=" + run, null).path("run").path("data").path("metrics"));
            }
            var row = new LinkedHashMap<String, Object>();
            String version = v.path("version").asText("");
            row.put("model", model);
            row.put("version", version);
            row.put("aliases", aliases.getOrDefault(version, ""));
            row.put("description", v.path("description").asText(""));
            row.put("status", v.path("status").asText(""));
            row.put("run", run);
            String primary = metrics.get(m.primaryMetric);
            row.put("primary", primary == null ? null : Double.valueOf(primary));
            row.put("metrics", summary(metrics, 8));
            row.put("created", time(v.path("creation_timestamp")));
            // the release record the release workflow writes as version tags (capisco.release.*)
            Map<String, String> tags = pairs(v.path("tags"));
            row.put("releasedAt", text(tags.get("capisco.release.at")));
            row.put("requestedBy", tags.getOrDefault("capisco.release.requested-by", ""));
            row.put("approvedBy", tags.getOrDefault("capisco.release.approved-by", ""));
            row.put("reason", tags.getOrDefault("capisco.release.reason", ""));
            row.put("verification", tags.getOrDefault("capisco.release.verification", ""));
            row.put("verificationError", tags.getOrDefault("capisco.release.verification-error", ""));
            rows.add(row);
            if (rows.size() > call.limit()) break;
        }
        return MlflowConnector.rows(rows, call.limit(), "Versions of an MLflow model");
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    /** Writes tags on a version (JSON object of names below capisco.), e.g. the release record. */
    private static final class SetTags implements ConnectorOperation {
        private final MlflowConnector m;

        SetTags(MlflowConnector m) {
            this.m = m;
        }

        @Override public String id() { return "set-tags"; }
        @Override public OperationKind kind() { return OperationKind.WRITE; }
        @Override public String label() { return "Note on a model version"; }
        @Override public List<ConnectorColumn> columns() { return List.of(); }

        @Override
        public List<ConnectorParam> params() {
            return List.of(p("model", true, "Model"), new ConnectorParam("version", true, "Version", null, 9),
                    new ConnectorParam("tags", true, "Tags (JSON object, names below capisco.)", null, 4000));
        }

        @Override
        public Map<String, Object> write(ConnectorCall call) {
            String model = param(call, "model", NAME, true);
            String version = param(call, "version", VERSION, true);
            Json tags;
            try {
                tags = Json.parse(call.params().getOrDefault("tags", ""));
            } catch (RuntimeException e) {
                throw ConnectorException.invalidParams("The tags are not JSON");
            }
            if (!tags.isObject() || tags.size() == 0 || tags.size() > 20) throw ConnectorException.invalidParams("Tags: a JSON object of 1 to 20 names");
            for (String key : tags.keys()) {
                if (!key.matches("capisco\\.[a-z0-9.-]{1,60}")) throw ConnectorException.invalidParams("Tag names start with capisco.: " + key);
            }
            for (String key : tags.keys()) {
                String value = tags.path(key).asText("");
                m.call(call.target(), "POST", "/model-versions/set-tag", Map.of("name", model, "version", version, "key", key,
                        "value", value.length() > 5000 ? value.substring(0, 5000) : value));
            }
            return Map.of("model", model, "version", version, "tags", tags.size());
        }
    }

    /** Points an alias (default production) at a version; the release workflow calls it after its approval. */
    private static final class Promote implements ConnectorOperation {
        private final MlflowConnector m;

        Promote(MlflowConnector m) {
            this.m = m;
        }

        @Override public String id() { return "promote"; }
        @Override public OperationKind kind() { return OperationKind.WRITE; }
        @Override public String label() { return "Make a version the production model"; }
        @Override public List<ConnectorColumn> columns() { return List.of(); }

        @Override
        public List<ConnectorParam> params() {
            return List.of(p("model", true, "Model"), new ConnectorParam("version", true, "Version", null, 9),
                    new ConnectorParam("alias", false, "Alias (default production)", null, 63));
        }

        @Override
        public Map<String, Object> write(ConnectorCall call) {
            String model = param(call, "model", NAME, true);
            String version = param(call, "version", VERSION, true);
            String alias = param(call, "alias", ALIAS, false);
            if (alias.isEmpty()) alias = "production";
            m.call(call.target(), "POST", "/registered-models/alias", Map.of("name", model, "alias", alias, "version", version));
            return Map.of("model", model, "version", version, "alias", alias);
        }
    }
}
