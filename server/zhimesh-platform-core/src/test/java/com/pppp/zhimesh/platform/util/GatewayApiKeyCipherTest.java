package com.pppp.zhimesh.platform.util;

import com.pppp.zhimesh.kernel.util.AesUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayApiKeyCipherTest {

    private String previousKey;

    @BeforeEach
    void setKey() {
        previousKey = AesUtil.AES_KEY;
        AesUtil.AES_KEY = "1234567890abcdef";
    }

    @AfterEach
    void restoreKey() {
        AesUtil.AES_KEY = previousKey;
    }

    @Test
    void encryptDecryptRoundTripIsIdempotentAndMasksPlaintext() {
        String plain = "sk-argusgate-live-secret-9f2c";
        String encrypted = GatewayApiKeyCipher.encrypt(plain);

        assertThat(encrypted).startsWith(GatewayApiKeyCipher.PREFIX);
        assertThat(encrypted).doesNotContain(plain);
        assertThat(GatewayApiKeyCipher.isEncrypted(encrypted)).isTrue();
        assertThat(GatewayApiKeyCipher.encrypt(encrypted)).isEqualTo(encrypted);
        assertThat(GatewayApiKeyCipher.decrypt(encrypted)).isEqualTo(plain);
        assertThat(GatewayApiKeyCipher.mask(encrypted)).isEqualTo("sk-a****9f2c");
    }

    @Test
    void handlesBlankShortAndLegacyPlaintextGracefully() {
        assertThat(GatewayApiKeyCipher.encrypt("")).isEmpty();
        assertThat(GatewayApiKeyCipher.decrypt("  ")).isEmpty();
        assertThat(GatewayApiKeyCipher.mask("")).isEmpty();

        String shortCipher = GatewayApiKeyCipher.encrypt("short123");
        assertThat(GatewayApiKeyCipher.mask(shortCipher)).isEqualTo("****");

        // Legacy unencrypted row still readable before R5-G migration runs
        assertThat(GatewayApiKeyCipher.isEncrypted("legacy-plain-key")).isFalse();
        assertThat(GatewayApiKeyCipher.decrypt("legacy-plain-key")).isEqualTo("legacy-plain-key");
    }
}
