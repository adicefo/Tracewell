package io.github.adicefo.tracewell.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The string helpers; the full ingest path is covered end to end in {@link IngestApiTest}. */
class IngestServiceTest {

    @Test
    void truncateKeepsShortValuesAndCutsLongOnes() {
        assertThat(IngestService.truncate(null, 3)).isNull();
        assertThat(IngestService.truncate("abc", 3)).isEqualTo("abc");
        assertThat(IngestService.truncate("abcd", 3)).isEqualTo("abc");
    }

    @Test
    void truncateNeverSplitsASurrogatePair() {
        String withEmoji = "ab😀"; // "ab" + one emoji made of two chars
        assertThat(IngestService.truncate(withEmoji, 3)).isEqualTo("ab");
    }

    @Test
    void withoutNulRemovesOnlyNulCharacters() {
        assertThat(IngestService.withoutNul(null)).isNull();
        assertThat(IngestService.withoutNul("a\0b\0")).isEqualTo("ab");
        assertThat(IngestService.withoutNul("plain")).isEqualTo("plain");
    }
}
