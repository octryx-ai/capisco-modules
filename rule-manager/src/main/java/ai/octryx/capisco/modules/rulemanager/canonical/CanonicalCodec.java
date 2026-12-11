package ai.octryx.capisco.modules.rulemanager.canonical;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic JSON serialization, SHA-256 content hashing, and rule/value-level diffing.
 */
public final class CanonicalCodec {

    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .serializationInclusion(JsonInclude.Include.NON_NULL)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();

    private CanonicalCodec() {}

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize canonical JSON: " + e.getMessage(), e);
        }
    }

    public static CanonicalRule readRule(String json) {
        try {
            return MAPPER.readValue(json, CanonicalRule.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid canonical rule JSON: " + e.getMessage(), e);
        }
    }

    public static PublicationDocument readDocument(String json) {
        try {
            return MAPPER.readValue(json, PublicationDocument.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid publication document JSON: " + e.getMessage(), e);
        }
    }

    public static Map<String, String> readStringMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid JSON map: " + e.getMessage(), e);
        }
    }

    public static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String ruleHash(CanonicalRule rule) {
        return sha256(toJson(rule));
    }

    /** Immutable snapshot stored in {@code rm_publication.document_json}. */
    public record PublicationDocument(
            int schemaVersion,
            long ruleSetId,
            String ruleSetName,
            String tenantId,
            String templateTechName,
            List<PublishedRuleEntry> rules) {

        public PublicationDocument {
            rules = rules == null ? List.of() : List.copyOf(rules);
        }
    }

    public record PublishedRuleEntry(
            String uuid,
            int position,
            String ruleHash,
            CanonicalRule rule) {}

    /** Rule-level + condition value-level diff between two ordered rule lists. */
    public record DiffResult(
            int addedCount,
            int removedCount,
            int modifiedCount,
            int movedCount,
            int unchangedCount,
            List<DiffItem> items) {}

    public record DiffItem(
            String status, // ADDED, REMOVED, MODIFIED, MOVED, UNCHANGED
            String uuid,
            String name,
            Integer fromPosition,
            Integer toPosition,
            CanonicalRule before,
            CanonicalRule after,
            List<ConditionValueDiff> conditionDiffs) {}

    public record ConditionValueDiff(
            String variable,
            String operator,
            List<String> addedValues,
            List<String> removedValues,
            int unchangedCount) {}

    public static DiffResult diff(List<PublishedRuleEntry> fromRules, List<PublishedRuleEntry> toRules) {
        Map<String, PublishedRuleEntry> beforeByUuid = new LinkedHashMap<>();
        for (PublishedRuleEntry e : fromRules) {
            beforeByUuid.put(e.uuid(), e);
        }
        Map<String, PublishedRuleEntry> afterByUuid = new LinkedHashMap<>();
        for (PublishedRuleEntry e : toRules) {
            afterByUuid.put(e.uuid(), e);
        }

        List<DiffItem> items = new ArrayList<>();
        int added = 0, removed = 0, modified = 0, moved = 0, unchanged = 0;

        for (PublishedRuleEntry after : toRules) {
            PublishedRuleEntry before = beforeByUuid.get(after.uuid());
            if (before == null) {
                added++;
                items.add(new DiffItem("ADDED", after.uuid(), after.rule().name(),
                        null, after.position(), null, after.rule(), List.of()));
            } else if (!Objects.equals(before.ruleHash(), after.ruleHash())) {
                modified++;
                items.add(new DiffItem("MODIFIED", after.uuid(), after.rule().name(),
                        before.position(), after.position(), before.rule(), after.rule(),
                        diffConditions(before.rule(), after.rule())));
            } else if (before.position() != after.position()) {
                moved++;
                items.add(new DiffItem("MOVED", after.uuid(), after.rule().name(),
                        before.position(), after.position(), before.rule(), after.rule(), List.of()));
            } else {
                unchanged++;
                items.add(new DiffItem("UNCHANGED", after.uuid(), after.rule().name(),
                        before.position(), after.position(), before.rule(), after.rule(), List.of()));
            }
        }

        for (PublishedRuleEntry before : fromRules) {
            if (!afterByUuid.containsKey(before.uuid())) {
                removed++;
                items.add(new DiffItem("REMOVED", before.uuid(), before.rule().name(),
                        before.position(), null, before.rule(), null, List.of()));
            }
        }

        return new DiffResult(added, removed, modified, moved, unchanged, items);
    }

    private static List<ConditionValueDiff> diffConditions(CanonicalRule before, CanonicalRule after) {
        Map<String, Set<String>> beforeVals = collectConditionValues(before);
        Map<String, Set<String>> afterVals = collectConditionValues(after);
        Set<String> allKeys = new LinkedHashSet<>();
        allKeys.addAll(beforeVals.keySet());
        allKeys.addAll(afterVals.keySet());

        List<ConditionValueDiff> diffs = new ArrayList<>();
        for (String key : allKeys) {
            Set<String> b = beforeVals.getOrDefault(key, Set.of());
            Set<String> a = afterVals.getOrDefault(key, Set.of());
            List<String> added = new ArrayList<>();
            List<String> removed = new ArrayList<>();
            int same = 0;
            for (String v : a) {
                if (b.contains(v)) same++;
                else added.add(v);
            }
            for (String v : b) {
                if (!a.contains(v)) removed.add(v);
            }
            if (!added.isEmpty() || !removed.isEmpty()) {
                String[] parts = key.split("\\|", 2);
                diffs.add(new ConditionValueDiff(parts[0], parts.length > 1 ? parts[1] : "", added, removed, same));
            }
        }
        return diffs;
    }

    private static Map<String, Set<String>> collectConditionValues(CanonicalRule rule) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (CanonicalRule.CanonicalCondition c : rule.conditions()) {
            String var = c.variable() == null ? "" : String.valueOf(c.variable().techName());
            String key = var + "|" + (c.operator() == null ? "" : c.operator());
            Set<String> set = out.computeIfAbsent(key, k -> new LinkedHashSet<>());
            collectValueStrings(c.value(), set);
        }
        return out;
    }

    private static void collectValueStrings(CanonicalRule.Value val, Set<String> out) {
        if (val == null) return;
        if (val instanceof CanonicalRule.TextValue tv) {
            out.addAll(tv.values());
        } else if (val instanceof CanonicalRule.EntryValue ev) {
            for (var e : ev.entries()) out.add(e.techValue());
        } else if (val instanceof CanonicalRule.ListRefValue lv) {
            out.add("list:" + lv.listId() + (lv.listName() != null ? " (" + lv.listName() + ")" : ""));
        } else if (val instanceof CanonicalRule.NumberValue nv) {
            for (var r : nv.ranges()) {
                if (r.low() != null && r.high() != null && r.low().compareTo(r.high()) == 0) {
                    out.add(r.low().toPlainString());
                } else {
                    out.add((r.low() == null ? "-inf" : r.low().toPlainString()) + ".."
                            + (r.high() == null ? "+inf" : r.high().toPlainString()));
                }
            }
        } else if (val instanceof CanonicalRule.CompositeValue cv) {
            for (var t : cv.terms()) collectValueStrings(t.value(), out);
        }
    }
}
