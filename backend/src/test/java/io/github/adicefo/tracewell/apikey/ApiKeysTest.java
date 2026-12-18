package io.github.adicefo.tracewell.apikey;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class ApiKeysTest {

    @Test
    void generatedKeyHas32RandomBytesAfterThePrefix() {
        ApiKeys.GeneratedApiKey generated = ApiKeys.generate();

        assertThat(generated.key()).startsWith("tw_").hasSize(46);
        assertThat(Base64.getUrlDecoder().decode(generated.key().substring(3))).hasSize(32);
    }

    @Test
    void prefixAndHashBelongToTheKey() {
        ApiKeys.GeneratedApiKey generated = ApiKeys.generate();

        assertThat(generated.prefix()).isEqualTo(generated.key().substring(0, 12));
        assertThat(generated.hash()).isEqualTo(ApiKeys.hash(generated.key())).matches("^[0-9a-f]{64}$");
    }

    @Test
    void hashIsHexSha256() {
        // Test vector from FIPS 180-2.
        assertThat(ApiKeys.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void keysAreUnique() {
        assertThat(ApiKeys.generate().key()).isNotEqualTo(ApiKeys.generate().key());
    }

    @Test
    void toStringNeverContainsTheKey() {
        ApiKeys.GeneratedApiKey generated = ApiKeys.generate();

        assertThat(generated.toString()).doesNotContain(generated.key()).doesNotContain(generated.hash());
    }
}
