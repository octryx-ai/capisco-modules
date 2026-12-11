package ai.octryx.capisco.modules.rulemanager;

import ai.octryx.capisco.modules.rulemanager.engine.ListPatternMatcher;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ListPatternMatcherTest {

    @Test
    void exactModeMatchesCaseSensitivelyAndTreatsWildcardsLiterally() {
        List<String> entries = List.of("Acme Corp", "Shop*#");
        assertThat(ListPatternMatcher.test("EXACT", entries, "Acme Corp").matched()).isTrue();
        assertThat(ListPatternMatcher.test("EXACT", entries, "acme corp").matched()).isFalse();
        assertThat(ListPatternMatcher.test("EXACT", entries, "Shop*#").matched()).isTrue();
        assertThat(ListPatternMatcher.test("EXACT", entries, "Shop123").matched()).isFalse();
    }

    @Test
    void ignoreCaseModeMatchesWithoutWildcards() {
        var res = ListPatternMatcher.test("EXACT_IGNORE_CASE", List.of("Merchant, Inc."), "merchant, inc.");
        assertThat(res.matched()).isTrue();
        assertThat(res.matchedEntry()).isEqualTo("Merchant, Inc.");
    }

    @Test
    void wildcardModeMatchesStarQuestionDigitAndEscapes() {
        List<String> entries = List.of(
                "Example Corp., Ltd.",
                "PAYPAL *STREAMING*",
                "SHOP-###",
                "ITEM\\*LITERAL",
                "CODE-?");

        var commaHit = ListPatternMatcher.test("WILDCARD", entries, "example corp., ltd.");
        assertThat(commaHit.matched()).isTrue();
        assertThat(commaHit.matchedEntry()).isEqualTo("Example Corp., Ltd.");

        var starHit = ListPatternMatcher.test("WILDCARD", entries, "paypal *streaming service");
        assertThat(starHit.matched()).isTrue();
        assertThat(starHit.matchedEntry()).isEqualTo("PAYPAL *STREAMING*");

        var digitHit = ListPatternMatcher.test("WILDCARD", entries, "SHOP-042");
        assertThat(digitHit.matched()).isTrue();
        assertThat(digitHit.matchedEntry()).isEqualTo("SHOP-###");
        assertThat(ListPatternMatcher.test("WILDCARD", entries, "SHOP-ABC").matched()).isFalse();

        var escapedHit = ListPatternMatcher.test("WILDCARD", entries, "item*literal");
        assertThat(escapedHit.matched()).isTrue();
        assertThat(ListPatternMatcher.test("WILDCARD", entries, "itemXYZliteral").matched()).isFalse();

        assertThat(ListPatternMatcher.test("WILDCARD", entries, "code-A").matched()).isTrue();
        assertThat(ListPatternMatcher.test("WILDCARD", entries, "code-AB").matched()).isFalse();
    }

    @Test
    void invalidEscapeFailsValidationOnSaveAndReportsInTest() {
        assertThatThrownBy(() -> ListPatternMatcher.validateForSave("WILDCARD", List.of("BAD\\aPATTERN*")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid wildcard escape");

        var res = ListPatternMatcher.test("WILDCARD", List.of("BAD\\aPATTERN*"), "BADaPATTERN");
        assertThat(res.matched()).isFalse();
        assertThat(res.invalidPatterns()).hasSize(1);
    }
}
