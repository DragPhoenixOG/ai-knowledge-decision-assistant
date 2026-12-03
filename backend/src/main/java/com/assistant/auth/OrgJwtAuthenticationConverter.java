package com.assistant.auth;

import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

/** Turns a verified JWT into an {@link OrgAuthenticationToken} (subject = organization id). */
public final class OrgJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID organizationId;
        try {
            organizationId = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new InvalidBearerTokenException("Token subject is not an organization id");
        }
        return new OrgAuthenticationToken(new OrgPrincipal(organizationId, jwt.getClaimAsString("email")), jwt);
    }
}
