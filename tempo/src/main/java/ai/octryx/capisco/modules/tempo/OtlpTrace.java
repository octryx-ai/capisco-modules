package ai.octryx.capisco.modules.tempo;

import ai.octryx.capisco.moduleapi.telemetry.Telemetry.Span;

import java.time.Instant;
import java.util.*;

/**
 * Spans from Tempo's trace answer (OTLP JSON: {@code trace.resourceSpans} or {@code batches}), with ids as hex and the
 * tenant of each span's resource. Ids may come as base64 (OTLP) or hex.
 */
final class OtlpTrace {

    record Read(Span span, String tenant) {}

    private OtlpTrace() {}

    static List<Read> spans(Json answer, String tenantAttribute) {
        Json resourceSpans = answer.path("trace").path("resourceSpans");
        if (!resourceSpans.isArray()) resourceSpans = answer.path("resourceSpans");
        if (!resourceSpans.isArray()) resourceSpans = answer.path("batches");
        var out = new ArrayList<Read>();
        for (Json rs : resourceSpans) {
            Map<String, String> resource = attributes(rs.path("resource").path("attributes"));
            String service = resource.getOrDefault("service.name", "");
            String tenant = resource.get(tenantAttribute);
            Json scopes = rs.path("scopeSpans").isArray() ? rs.path("scopeSpans") : rs.path("instrumentationLibrarySpans");
            for (Json scope : scopes) {
                for (Json s : scope.path("spans")) out.add(new Read(span(s, service, resource), tenant));
            }
        }
        out.sort(Comparator.comparing(r -> r.span().start()));
        return out;
    }

    private static Span span(Json s, String service, Map<String, String> resource) {
        long start = Long.parseLong(s.path("startTimeUnixNano").asText("0"));
        long end = Long.parseLong(s.path("endTimeUnixNano").asText("0"));
        String code = s.path("status").path("code").asText("");
        String status = code.contains("ERROR") || code.equals("2") ? "Error" : code.contains("OK") || code.equals("1") ? "Ok" : "Unset";
        String kind = s.path("kind").asText("").replace("SPAN_KIND_", "");
        kind = kind.isEmpty() ? "" : kind.charAt(0) + kind.substring(1).toLowerCase(Locale.ROOT);
        return new Span(Instant.ofEpochSecond(start / 1_000_000_000L, start % 1_000_000_000L), hex(s.path("traceId").asText("")),
                hex(s.path("spanId").asText("")), hex(s.path("parentSpanId").asText("")), service, s.path("name").asText(""),
                Math.max(0, end - start) / 1e6, status, s.path("status").path("message").asText(""), kind,
                attributes(s.path("attributes")), resource);
    }

    /** OTLP key-value lists as text: string, int, double and bool values; arrays and maps as their JSON text. */
    static Map<String, String> attributes(Json list) {
        var out = new TreeMap<String, String>();
        for (Json kv : list) {
            Json v = kv.path("value");
            String text = null;
            for (String type : List.of("stringValue", "intValue", "doubleValue", "boolValue")) {
                Json x = v.path(type);
                if (!x.isMissing()) { text = x.asText(""); break; }
            }
            out.put(kv.path("key").asText(""), text == null ? "" : text);
        }
        return out;
    }

    /**
     * Hex ids stay, padded with the leading zeros Tempo's search leaves out (16 or 32 digits); base64 ids (OTLP JSON)
     * become hex; anything else is left out.
     */
    static String hex(String id) {
        if (id == null || id.isEmpty()) return "";
        if (id.matches("[0-9a-fA-F]{1,32}")) {
            String lower = id.toLowerCase(Locale.ROOT);
            return "0".repeat((lower.length() > 16 ? 32 : 16) - lower.length()) + lower;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(id);
            var sb = new StringBuilder();
            for (byte b : bytes) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
