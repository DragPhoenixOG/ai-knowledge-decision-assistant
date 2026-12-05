package com.assistant.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.config.AppProperties;
import com.assistant.config.CitedPageProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class PublicDocumentLinksTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final String TOKEN = "ast_example";
    private static final UUID DOCUMENT = UUID.randomUUID();
    private static final Pattern LINK = Pattern.compile(".*/pages/(\\d+)\\?expires=(\\d+)&signature=([A-Za-z0-9_-]+)");

    private static PublicDocumentLinks links(boolean enabled, String secret, Instant now) {
        AppProperties props = new AppProperties(null, "http://api.test/",
            new AppProperties.Jwt(secret, Duration.ofHours(1), "test"), null, null, null, null, null, null, null);
        return new PublicDocumentLinks(props, new CitedPageProperties(enabled, Duration.ofHours(24)),
            Clock.fixed(now, ZoneOffset.UTC));
    }

    private static Matcher parts(String url) {
        Matcher m = LINK.matcher(url);
        assertThat(m.matches()).as(url).isTrue();
        return m;
    }

    @Test
    void aLinkOpensItsPageUntilItExpires() {
        PublicDocumentLinks signer = links(true, "secret-one", NOW);
        String url = signer.pageUrl(TOKEN, DOCUMENT, 2);
        assertThat(url).startsWith("http://api.test/api/public/assistants/ast_example/documents/" + DOCUMENT + "/pages/2?");
        Matcher m = parts(url);
        long expires = Long.parseLong(m.group(2));
        assertThat(expires).isEqualTo(NOW.plus(Duration.ofHours(24)).getEpochSecond());

        assertThat(signer.check(TOKEN, DOCUMENT, 2, expires, m.group(3))).isEqualTo(PublicDocumentLinks.Check.VALID);
        assertThat(links(true, "secret-one", NOW.plus(Duration.ofHours(25))).check(TOKEN, DOCUMENT, 2, expires, m.group(3)))
            .isEqualTo(PublicDocumentLinks.Check.EXPIRED);
    }

    @Test
    void changingAnyPartOrTheServerKeyInvalidatesIt() {
        PublicDocumentLinks signer = links(true, "secret-one", NOW);
        Matcher m = parts(signer.pageUrl(TOKEN, DOCUMENT, 2));
        long expires = Long.parseLong(m.group(2));
        String signature = m.group(3);

        assertThat(signer.check(TOKEN, DOCUMENT, 3, expires, signature)).isEqualTo(PublicDocumentLinks.Check.INVALID);
        assertThat(signer.check("ast_other", DOCUMENT, 2, expires, signature)).isEqualTo(PublicDocumentLinks.Check.INVALID);
        assertThat(signer.check(TOKEN, UUID.randomUUID(), 2, expires, signature)).isEqualTo(PublicDocumentLinks.Check.INVALID);
        assertThat(signer.check(TOKEN, DOCUMENT, 2, expires + 86_400, signature)).as("a later expiry")
            .isEqualTo(PublicDocumentLinks.Check.INVALID);
        assertThat(signer.check(TOKEN, DOCUMENT, 2, expires, null)).isEqualTo(PublicDocumentLinks.Check.INVALID);
        assertThat(links(true, "secret-two", NOW).check(TOKEN, DOCUMENT, 2, expires, signature))
            .as("another server key").isEqualTo(PublicDocumentLinks.Check.INVALID);
    }

    @Test
    void switchedOffReferencesGetNoLinkAndNoLinkWorks() {
        Matcher m = parts(links(true, "secret-one", NOW).pageUrl(TOKEN, DOCUMENT, 2));
        PublicDocumentLinks off = links(false, "secret-one", NOW);

        assertThat(off.pageUrl(TOKEN, DOCUMENT, 2)).isNull();
        assertThat(off.check(TOKEN, DOCUMENT, 2, Long.parseLong(m.group(2)), m.group(3)))
            .isEqualTo(PublicDocumentLinks.Check.INVALID);
    }
}
