package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.example.sync.config.PasswordResolver;

/**
 * Druid 密码加解密：私钥加密 → 公钥解密。
 */
class PasswordResolverTest {

    private static String[] newKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        KeyPair pair = generator.generateKeyPair();
        return new String[] {
                Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded())
        };
    }

    @Test
    void without_public_key_returns_plain_text() {
        assertThat(PasswordResolver.decryptIfNeeded("k", null, "plain")).isEqualTo("plain");
        assertThat(PasswordResolver.decryptIfNeeded("k", "   ", "plain")).isEqualTo("plain");
        assertThat(PasswordResolver.decryptIfNeeded("k", "", "")).isEmpty();
    }

    @Test
    void encrypted_password_is_decrypted_by_public_key() throws Exception {
        String[] pair = newKeyPair();
        String publicKey = pair[0];
        String privateKey = pair[1];

        String cipher = PasswordResolver.encrypt(privateKey, "MySecret123");

        assertThat(cipher).isNotEqualTo("MySecret123");
        assertThat(PasswordResolver.decryptIfNeeded("k", publicKey, cipher)).isEqualTo("MySecret123");
    }

    @Test
    void wrong_public_key_fails_fast() throws Exception {
        String[] mine = newKeyPair();
        String[] other = newKeyPair();
        String cipher = PasswordResolver.encrypt(other[1], "MySecret123");

        assertThatThrownBy(() -> PasswordResolver.decryptIfNeeded("k", mine[0], cipher))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("解密失败");
    }

    @Test
    void empty_password_with_encryption_enabled_fails() throws Exception {
        String[] pair = newKeyPair();

        assertThatThrownBy(() -> PasswordResolver.decryptIfNeeded("k", pair[0], ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("为空");
    }
}
