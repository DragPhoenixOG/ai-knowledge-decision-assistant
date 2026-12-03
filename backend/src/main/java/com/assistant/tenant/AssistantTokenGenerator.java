package com.assistant.tenant;

import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

/**
 * Generates public assistant tokens: 256 bits from {@link SecureRandom}, base64url-encoded,
 * with an {@code ast_} prefix so a leaked token is easy to recognise (e.g. by secret
 * scanners). 47 characters in total; not sequential, not guessable.
 */
@Component
public class AssistantTokenGenerator {

    public static final String PREFIX = "ast_";
    private static final int RANDOM_BYTES = 32;

    private final SecureRandom random = new SecureRandom();

    public String newToken() {
        byte[] bytes = new byte[RANDOM_BYTES];
        random.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
