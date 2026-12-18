package io.github.adicefo.tracewell.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;

class JwtConfigTest {

    @Test
    void usesConfiguredBase64Secret() {
        byte[] bytes = new byte[48];
        bytes[0] = 7;

        SecretKey key = JwtConfig.signingKey(Base64.getEncoder().encodeToString(bytes));

        assertThat(key.getEncoded()).isEqualTo(bytes);
    }

    @Test
    void generatesRandomKeyWhenSecretIsBlank() {
        SecretKey first = JwtConfig.signingKey("  ");
        SecretKey second = JwtConfig.signingKey(null);

        assertThat(first.getEncoded()).hasSize(32);
        assertThat(first.getEncoded()).isNotEqualTo(second.getEncoded());
    }

    @Test
    void rejectsSecretShorterThan32Bytes() {
        String tooShort = Base64.getEncoder().encodeToString(new byte[31]);

        assertThatThrownBy(() -> JwtConfig.signingKey(tooShort))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 32 bytes");
    }

    @Test
    void rejectsSecretThatIsNotBase64() {
        assertThatThrownBy(() -> JwtConfig.signingKey("this is not base64!"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("base64");
    }
}
