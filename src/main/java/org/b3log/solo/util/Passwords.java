/*
 * Solo - A small and beautiful blogging system written in Java.
 * Copyright (c) 2010-present, b3log.org
 *
 * Solo is licensed under Mulan PSL v2.
 * You can use this software according to the terms and conditions of the Mulan PSL v2.
 * You may obtain a copy of Mulan PSL v2 at:
 *         http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND, EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT, MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
 * See the Mulan PSL v2 for more details.
 */
package org.b3log.solo.util;

import org.apache.commons.lang3.StringUtils;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Password hashing utilities (PBKDF2WithHmacSHA256).
 *
 * @author maxf
 * @since 4.5.0
 */
public final class Passwords {

    /**
     * Minimum password length.
     */
    public static final int MIN_LENGTH = 6;

    /**
     * Maximum password length.
     */
    public static final int MAX_LENGTH = 128;

    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int ITERATIONS = 120000;
    private static final int KEY_LENGTH = 256;
    private static final int SALT_LENGTH = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Hashes the specified raw password with a random salt.
     *
     * @param password the specified raw password
     * @return encoded hash, format: pbkdf2$iterations$saltBase64$hashBase64
     */
    public static String hash(final String password) {
        final byte[] salt = new byte[SALT_LENGTH];
        RANDOM.nextBytes(salt);
        final byte[] hash = pbkdf2(password.toCharArray(), salt, ITERATIONS);
        return "pbkdf2$" + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt) +
                "$" + Base64.getEncoder().encodeToString(hash);
    }

    /**
     * Verifies the specified raw password against the specified encoded hash.
     *
     * @param password the specified raw password
     * @param stored   the specified encoded hash
     * @return {@code true} if matched, {@code false} otherwise
     */
    public static boolean verify(final String password, final String stored) {
        if (StringUtils.isBlank(password) || StringUtils.isBlank(stored)) {
            return false;
        }
        final String[] parts = StringUtils.split(stored, '$');
        if (null == parts || 4 != parts.length || !"pbkdf2".equals(parts[0])) {
            return false;
        }
        try {
            final int iterations = Integer.parseInt(parts[1]);
            if (iterations < 10000 || iterations > 1000000) {
                return false;
            }
            final byte[] salt = Base64.getDecoder().decode(parts[2]);
            final byte[] expected = Base64.getDecoder().decode(parts[3]);
            final byte[] actual = pbkdf2(password.toCharArray(), salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (final Exception e) {
            return false;
        }
    }

    /**
     * Checks whether the specified raw password is valid.
     *
     * @param password the specified raw password
     * @return {@code true} if valid, {@code false} otherwise
     */
    public static boolean valid(final String password) {
        return null != password && password.length() >= MIN_LENGTH && password.length() <= MAX_LENGTH;
    }

    private static byte[] pbkdf2(final char[] password, final byte[] salt, final int iterations) {
        try {
            final PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_LENGTH);
            try {
                return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
            } finally {
                spec.clearPassword();
            }
        } catch (final Exception e) {
            throw new IllegalStateException("Hashes password failed", e);
        }
    }

    private Passwords() {
    }
}
