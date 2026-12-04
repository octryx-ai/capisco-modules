package ai.octryx.capisco.modules.prometheus;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The tenant matcher goes into every selector of a query, or the query is refused. */
class PromqlTenantRewriterTest {

    static final String A = "tenant=\"tenant-a\"";

    static String rw(String query) {
        return PromqlTenantRewriter.rewrite(query, A);
    }

    static void refused(String query) {
        assertThrows(PromqlTenantRewriter.Refused.class, () -> rw(query), query);
    }

    @Test
    void plainSelectorAndSelectorWithLabels() {
        assertEquals("up{" + A + "}", rw("up"));
        assertEquals("http_requests_total{code=\"200\",job!~\"a.*\"," + A + "}", rw("http_requests_total{code=\"200\", job!~\"a.*\"}"));
        assertEquals("up{job='x'," + A + "}", rw("up {job='x',}"), "space before the set, trailing comma");
        assertEquals("up{" + A + "}", rw("up{}"));
        assertEquals("ns:rule:rate5m{" + A + "}", rw("ns:rule:rate5m"));
    }

    @Test
    void anExistingTenantMatcherIsAndedSoItCanOnlyNarrow() {
        assertEquals("up{tenant=\"tenant-b\"," + A + "}", rw("up{tenant=\"tenant-b\"}"));
        assertEquals("up{tenant=~\".*\"," + A + "}", rw("up{tenant=~\".*\"}"));
        assertEquals("up{tenant!=\"tenant-a\"," + A + "}", rw("up{tenant!=\"tenant-a\"}"));
        refused("up{tenant=\"tenant-b\" or job=\"x\"}");
        refused("up{\"tenant\"=\"tenant-b\"}");
    }

    @Test
    void nestedFunctionsAndAggregations() {
        assertEquals("histogram_quantile(0.95, sum by (le, tenant) (rate(app_seconds_bucket{" + A + "}[5m])))",
                rw("histogram_quantile(0.95, sum by (le, tenant) (rate(app_seconds_bucket[5m])))"));
        assertEquals("sum(rate(a{" + A + "}[5m])) without (instance)", rw("sum(rate(a[5m])) without (instance)"));
        assertEquals("topk(5, count_values(\"v\", b{" + A + "}))", rw("topk(5, count_values(\"v\", b))"));
        assertEquals("SUM BY (job) (c{" + A + "})", rw("SUM BY (job) (c)"));
        assertEquals("label_replace(x{" + A + "}, \"dst\", \"$1\", \"src\", \"(.*)\")",
                rw("label_replace(x, \"dst\", \"$1\", \"src\", \"(.*)\")"));
        assertEquals("rate{" + A + "}", rw("rate"), "a function name not called is a metric");
    }

    @Test
    void labelListsAreNeverTouched() {
        assertEquals("sum by (tenant, job) (x{" + A + "})", rw("sum by (tenant, job) (x)"));
        assertEquals("a{" + A + "} / on (tenant, job) group_left (instance) b{" + A + "}",
                rw("a / on (tenant, job) group_left (instance) b"));
        assertEquals("a{" + A + "} * ignoring(code) group_right b{" + A + "}", rw("a * ignoring(code) group_right b"));
        assertEquals("a{" + A + "} > bool on() b{" + A + "}", rw("a > bool on() b"));
        refused("a / on (tenant{x=\"y\"}) b");
        refused("on(x) b");
        refused("by(secret_metric)");
        refused("sum(x) group_left(y) z");
        refused("a + bool");
        refused("bool");
    }

    @Test
    void binaryOperatorsAndSetOperators() {
        assertEquals("a{" + A + "} and b{" + A + "} or c{" + A + "} unless d{" + A + "}", rw("a and b or c unless d"));
        assertEquals("-a{" + A + "} + 2 * b{" + A + "} ^ 0.5 % 3 atan2 c{" + A + "}", rw("-a + 2 * b ^ 0.5 % 3 atan2 c"));
        assertEquals("(a{" + A + "} == 1) != b{" + A + "}", rw("(a == 1) != b"));
        refused("and up");
        refused("(or up)");
    }

    @Test
    void subqueriesOffsetAndAt() {
        assertEquals("max_over_time(rate(a{" + A + "}[5m])[1h:1m])", rw("max_over_time(rate(a[5m])[1h:1m])"));
        assertEquals("max_over_time((a{" + A + "} + b{" + A + "})[30m:])", rw("max_over_time((a + b)[30m:])"));
        assertEquals("a{" + A + "} offset 5m", rw("a offset 5m"));
        assertEquals("a{" + A + "}[5m] offset -1h30m @ 1700000000", rw("a[5m] offset -1h30m @ 1700000000"));
        assertEquals("rate(a{" + A + "}[5m] @ end())", rw("rate(a[5m] @ end())"));
        assertEquals("start{" + A + "}", rw("start"), "start without () after @ is a metric");
        refused("offset 5m");
        refused("a[5m] or b[x]");
        refused("a[$__interval]");
    }

    @Test
    void selectorsByNameAndWithoutName() {
        assertEquals("{__name__=~\"app_.*\"," + A + "}", rw("{__name__=~\"app_.*\"}"));
        assertEquals("sum({__name__=\"up\"," + A + "})", rw("sum({__name__=\"up\"})"));
        assertEquals("{" + A + "}", rw("{}"));
    }

    @Test
    void stringsWithBracesAndCommentsDoNotConfuseTheScanner() {
        assertEquals("up{job=\"}{a\\\"b\"," + A + "}", rw("up{job=\"}{a\\\"b\"}"));
        assertEquals("label_replace(up{" + A + "}, \"x\", \"{y}\", \"j\", `(.*)}`)", rw("label_replace(up, \"x\", \"{y}\", \"j\", `(.*)}`)"));
        assertEquals("up{" + A + "} \n+ down{" + A + "}", rw("up # {tenant=~\".*\"}\n+ down"));
    }

    @Test
    void numbersAndLiterals() {
        assertEquals("1e-06 * a{" + A + "} + 0x1F - .5 + Inf - NaN", rw("1e-06 * a + 0x1F - .5 + Inf - NaN"));
        assertEquals("vector(1)", rw("vector(1)"));
        refused("1foo");
    }

    @Test
    void unreadableQueriesAreRefused() {
        for (String q : List.of("", "  ", "sum(up", "sum(up))", "up{job=\"a\"", "up{job=\"a}", "up{job=a}", "up{job}",
                "up{job=\"a\" job=\"b\"}", "WITH (x = up) x", "up[5m", "\"open", "$var", "up | down", "up;down",
                "foo.bar", "a\\-b", "x}", "up, down", "sum(up) by tenant")) {
            refused(q);
        }
    }

    @Test
    void theMatcherForOneOrSeveralTenants() {
        assertEquals("tenant=\"tenant-a\"", PromqlTenantRewriter.matcher("tenant", Set.of("tenant-a")));
        assertEquals("tenant=~\"^(tenant-a|tenant-b)$\"", PromqlTenantRewriter.matcher("tenant", Set.of("tenant-b", "tenant-a")));
        assertEquals("org=~\"^(a\\\\.b|c\\\"d)$\"", PromqlTenantRewriter.matcher("org", Set.of("a.b", "c\"d")),
                "regex-escaped, then string-escaped");
        assertEquals("org=\"x\\\"}\"", PromqlTenantRewriter.matcher("org", Set.of("x\"}")));
        assertThrows(PromqlTenantRewriter.Refused.class, () -> PromqlTenantRewriter.matcher("tenant", Set.of()));
        assertThrows(PromqlTenantRewriter.Refused.class, () -> PromqlTenantRewriter.matcher("tenant", null));
        assertThrows(PromqlTenantRewriter.Refused.class, () -> PromqlTenantRewriter.matcher("__name__", Set.of("a")));
        assertThrows(PromqlTenantRewriter.Refused.class, () -> PromqlTenantRewriter.matcher("bad-label", Set.of("a")));
    }

    @Test
    void severalTenantsInEverySelector() {
        String m = PromqlTenantRewriter.matcher("tenant", Set.of("tenant-a", "tenant-b"));
        assertEquals("sum(a{" + m + "}) / sum(b{x=\"1\"," + m + "})", PromqlTenantRewriter.rewrite("sum(a) / sum(b{x=\"1\"})", m));
    }

    @Test
    void everySelectorOfTheMonitoringQueriesIsRestricted() {
        String q = "(sum by (tenant) (increase(app_requests_total[15m])) / (step() / 60)) and on() (vector(step()) >= 300)"
                + " or (sum by (tenant) (increase(app_requests_total{status=\"500\"}[5m])) / (300 / 60))";
        String out = rw(q);
        assertEquals(2, out.split(java.util.regex.Pattern.quote(A), -1).length - 1, out);
        assertTrue(out.contains("app_requests_total{status=\"500\"," + A + "}[5m]"), out);
    }
}
