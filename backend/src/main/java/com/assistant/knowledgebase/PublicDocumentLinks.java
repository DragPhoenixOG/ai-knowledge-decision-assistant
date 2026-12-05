package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import com.assistant.config.CitedPageProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Builds and checks the links behind an answer's citations. Each link opens one cited page,
 * never a whole document, and only for a limited time:
 *
 * <pre>{api}/api/public/assistants/{token}/documents/{id}/pages/{page}?expires={epoch s}&amp;signature={HMAC}</pre>
 *
 * The signature covers the token, the document, the page and the expiry, so a link can't be
 * edited to reach another page, another document or another organization, and holding an
 * assistant token (which is public: it is in the embed snippet) is not enough to make one. Only
 * an answer that cited the page hands one out. Replacing the assistant's token retires its links.
 *
 * <p>The signing key is derived from {@code JWT_SECRET}, so there is no extra secret to manage and
 * the key is never the JWT key itself.
 */
@Component
public class PublicDocumentLinks {

    /** What checking a link found. */
    public enum Check { VALID, EXPIRED, INVALID }

    private static final String ALGORITHM = "HmacSHA256";

    private final String apiBaseUrl;
    private final CitedPageProperties settings;
    private final SecretKeySpec key;
    private final Clock clock;

    @Autowired
    public PublicDocumentLinks(AppProperties props, CitedPageProperties settings) {
        this(props, settings, Clock.systemUTC());
    }

    /** With another clock, for tests. */
    public PublicDocumentLinks(AppProperties props, CitedPageProperties settings, Clock clock) {
        this.apiBaseUrl = props.normalizedApiBaseUrl();
        this.settings = settings;
        this.clock = clock;
        String secret = props.jwt() == null ? null : props.jwt().secret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET must be set: it also signs the links to cited pages.");
        }
        this.key = new SecretKeySpec(hmac(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM),
            "cited-page-links/v1"), ALGORITHM);
    }

    /** The link that opens {@code page} of a document, or null when cited-page links are off. */
    public String pageUrl(String assistantToken, UUID documentId, int page) {
        if (!settings.enabled()) {
            return null;
        }
        long expires = clock.instant().plus(settings.linkTtl()).getEpochSecond();
        return apiBaseUrl + "/api/public/assistants/" + URLEncoder.encode(assistantToken, StandardCharsets.UTF_8)
            + "/documents/" + documentId + "/pages/" + page
            + "?expires=" + expires + "&signature=" + signature(assistantToken, documentId, page, expires);
    }

    /** Whether a link's parameters are ones this server signed, and still in time. */
    public Check check(String assistantToken, UUID documentId, int page, Long expires, String signature) {
        if (!settings.enabled() || expires == null || signature == null) {
            return Check.INVALID;
        }
        byte[] expected = signature(assistantToken, documentId, page, expires).getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.US_ASCII))) {
            return Check.INVALID;
        }
        return clock.instant().getEpochSecond() > expires ? Check.EXPIRED : Check.VALID;
    }

    private String signature(String assistantToken, UUID documentId, int page, long expires) {
        String signed = assistantToken + "\n" + documentId + "\n" + page + "\n" + expires;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(key, signed));
    }

    private static byte[] hmac(SecretKeySpec key, String data) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
        }
    }
}
