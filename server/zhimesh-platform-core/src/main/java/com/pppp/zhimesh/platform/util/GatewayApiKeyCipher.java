package com.pppp.zhimesh.platform.util;

import com.pppp.zhimesh.kernel.util.AesUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

/**
 * Idempotent AES encryption/decryption and display masking for {@code adi_model_platform.api_key}.
 *
 * <p>Stored ciphertexts carry the {@value #PREFIX} marker so legacy plaintext rows during
 * migration cutover (or raw-SQL test fixtures) can be distinguished cleanly from encrypted rows.</p>
 */
@Slf4j
public final class GatewayApiKeyCipher {

    public static final String PREFIX = "enc:v1:";

    private GatewayApiKeyCipher() {
    }

    public static boolean isEncrypted(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    public static String encrypt(String plainOrCipher) {
        if (StringUtils.isBlank(plainOrCipher)) {
            return "";
        }
        String trimmed = plainOrCipher.strip();
        if (isEncrypted(trimmed)) {
            return trimmed;
        }
        requireAesKey();
        return PREFIX + AesUtil.encrypt(trimmed);
    }

    public static String decrypt(String stored) {
        if (StringUtils.isBlank(stored)) {
            return "";
        }
        String trimmed = stored.strip();
        if (isEncrypted(trimmed)) {
            requireAesKey();
            return AesUtil.decrypt(trimmed.substring(PREFIX.length()));
        }
        return trimmed;
    }

    public static String mask(String stored) {
        if (StringUtils.isBlank(stored)) {
            return "";
        }
        String plain;
        try {
            plain = decrypt(stored);
        } catch (RuntimeException e) {
            log.warn("Failed to decrypt stored gateway api_key for masking; returning generic mask");
            return "****";
        }
        if (StringUtils.isBlank(plain)) {
            return "";
        }
        if (plain.length() <= 8) {
            return "****";
        }
        return plain.substring(0, 4) + "****" + plain.substring(plain.length() - 4);
    }

    private static void requireAesKey() {
        if (StringUtils.isBlank(AesUtil.AES_KEY)) {
            throw new IllegalStateException("ZHIMESH_ENCRYPT_AES_KEY (AesUtil.AES_KEY) is not initialized");
        }
    }
}
