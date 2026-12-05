package com.assistant.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The links behind an answer's numbered citations.
 *
 * @param enabled  give each reference a link that opens the cited page; off, references carry no
 *                 link and no page is served
 * @param linkTtl  how long a link works after the answer that handed it out
 */
@ConfigurationProperties(prefix = "app.cited-pages")
public record CitedPageProperties(@DefaultValue("true") boolean enabled, @DefaultValue("24h") Duration linkTtl) {
}
