package ai.octryx.capisco.modules.search;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;

import java.util.regex.Pattern;

/**
 * Where a log line's parts live in the documents: ECS names by default ({@code @timestamp}, {@code message},
 * {@code log.level}, {@code service.name} ...), all configurable, e.g. for the OpenTelemetry layout of a pipeline.
 */
record SearchFields(String index, String time, String body, String severity, String service, String host, String traceId,
                    String spanId, String tenant, String attributePrefix, String resourcePrefix) {

    static final Pattern FIELD = Pattern.compile("[A-Za-z_@][A-Za-z0-9_.@-]{0,99}");
    static final Pattern INDEX = Pattern.compile("[a-z0-9*][a-z0-9*._,-]{0,199}");

    static SearchFields ecs(String index) {
        return new SearchFields(index, "@timestamp", "message", "log.level", "service.name", "host.name", "trace.id", "span.id",
                "tenant.id", "labels.", "");
    }

    SearchFields {
        if (index == null || !INDEX.matcher(index).matches() || index.contains("..")) {
            throw new IllegalStateException("app.connectors.search.index: invalid index pattern");
        }
        for (String f : new String[]{time, body, severity, service, host, traceId, spanId, tenant}) {
            if (f == null || !FIELD.matcher(f).matches()) throw new IllegalStateException("app.connectors.search: invalid field name " + f);
        }
        attributePrefix = attributePrefix == null ? "" : attributePrefix;
        resourcePrefix = resourcePrefix == null ? "" : resourcePrefix;
    }

    /** A widget field as a document field; the tenant field is never a filter. */
    String of(String field) {
        String name = switch (field) {
            case "severity" -> severity;
            case "service" -> service;
            case "host" -> host;
            default -> field.startsWith("attr.") ? attributePrefix + field.substring(5)
                    : field.startsWith("resource.") ? resourcePrefix + field.substring(9) : field;
        };
        if (!FIELD.matcher(name).matches() || name.equals(tenant)) {
            throw new ConnectorException(ConnectorException.BAD_REQUEST, "invalidParams", "Not a field of these logs: " + field);
        }
        return name;
    }
}
