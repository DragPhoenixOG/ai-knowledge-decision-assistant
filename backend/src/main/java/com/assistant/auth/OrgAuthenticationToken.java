package com.assistant.auth;

import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** Authentication for a request carrying a valid organization JWT. */
public class OrgAuthenticationToken extends AbstractAuthenticationToken {

    private final OrgPrincipal principal;
    private final transient Jwt jwt;

    public OrgAuthenticationToken(OrgPrincipal principal, Jwt jwt) {
        super(List.of(new SimpleGrantedAuthority("ROLE_ORGANIZATION")));
        this.principal = principal;
        this.jwt = jwt;
        setAuthenticated(true);
    }

    @Override
    public OrgPrincipal getPrincipal() {
        return principal;
    }

    @Override
    public Jwt getCredentials() {
        return jwt;
    }

    @Override
    public String getName() {
        return principal.organizationId().toString();
    }
}
