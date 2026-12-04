package ai.octryx.capisco.modules.prometheus;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The module's own JSON reader: what the store answers is read exactly, anything else is refused. */
class JsonTest {

    @Test
    void readsAStoreAnswer() {
        var root = Json.parse(" {\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[{\"metric\":"
                + "{\"__name__\":\"up\",\"job\":\"a\\\"b\\u00e9\"},\"value\":[1793786400.123,\"1\"]}]},\"n\":null,\"ok\":true} ");
        assertEquals("success", root.path("status").asText());
        var result = root.path("data").path("result");
        assertTrue(result.isArray());
        assertEquals(1, result.size());
        var series = new ArrayList<Json>();
        result.forEach(series::add);
        assertEquals("a\"bé", series.getFirst().path("metric").get("job").asText());
        var sample = series.getFirst().path("value");
        assertTrue(sample.get(0).isNumber());
        assertEquals(1793786400.123, sample.get(0).asDouble());
        assertEquals("1", sample.get(1).asText());
        assertTrue(root.path("n").isNull());
        assertEquals("fallback", root.path("n").asText("fallback"));
        assertEquals("", root.path("missing").asText(""));
        assertNull(root.path("data").get("missing"));
        assertEquals("true", root.path("ok").asText());
    }

    @Test
    void refusesWhatIsNotJson() {
        for (String bad : List.of("", "{", "{\"a\":}", "[1,]", "{\"a\":1} x", "tru", "{'a':1}", "[\"\u0001\"]", "01x")) {
            assertThrows(IllegalArgumentException.class, () -> Json.parse(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> Json.parse("[".repeat(100) + "]".repeat(100)), "nesting is capped");
    }
}
