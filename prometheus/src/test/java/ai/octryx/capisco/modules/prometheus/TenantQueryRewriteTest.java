package ai.octryx.capisco.modules.prometheus;

import ai.octryx.capisco.moduleapi.connector.ConnectorException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** End to end through the connector: what a tenant-scoped caller's query looks like when it reaches the store. */
class TenantQueryRewriteTest extends StandInStore {

    @Test
    void restrictedQueriesThatCannotBeRewrittenAreRefusedBeforeAnythingIsSent() {
        scope = () -> Optional.of(Set.of("tenant-a"));
        var r = registry(connector(200, 1500, 0), null);
        for (String q : List.of("WITH (x = up) x", "up{job=\"a\" or job=\"b\"}", "up[$__interval]", "sum(up")) {
            var e = assertThrows(ConnectorException.class, () -> read(r, "table", Map.of("query", q)), q);
            assertTrue(List.of("notTenantSafe", "metricNotAllowed").contains(e.code()), q + ": " + e.code());
        }
        assertEquals("notTenantSafe", assertThrows(ConnectorException.class,
                () -> read(r, "table", Map.of("query", "up{job=\"a\" or tenant=\"tenant-b\"}"))).code());
        assertTrue(queries.isEmpty(), "nothing may reach the store");
    }

    @Test
    void aTenantMatcherOfTheQueryIsAndedNeverReplaced() {
        scope = () -> Optional.of(Set.of("tenant-a"));
        var r = registry(connector(200, 1500, 0), null);
        read(r, "table", Map.of("query", "up{tenant=\"tenant-b\"}"));
        assertEquals("up{tenant=\"tenant-b\",tenant=\"tenant-a\"}", queries.getLast().get("query").getFirst(),
                "both matchers must hold: no series");
    }

    @Test
    void theTenantLabelIsConfigurable() {
        scope = () -> Optional.of(Set.of("tenant-a"));
        var c = new PrometheusConnector(() -> scope.visibleTenantKeys(), k -> null, 200, 1500, 8, 0,
                Clock.fixed(NOW, ZoneOffset.UTC), List.of("up"), List.of("job"), "org_id");
        read(registry(c, null), "table", Map.of("query", "up"));
        assertEquals("up{org_id=\"tenant-a\"}", queries.getLast().get("query").getFirst());
        assertEquals("org_id", c.labels().getFirst());
        assertThrows(IllegalStateException.class, () -> new PrometheusConnector(() -> Optional.empty(), k -> null, 1, 10, 1, 0,
                Clock.systemUTC(), List.of(), List.of(), "__name__"));
    }
}
