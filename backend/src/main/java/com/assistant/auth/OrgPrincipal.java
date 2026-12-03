package com.assistant.auth;

import java.util.UUID;

/**
 * The authenticated organization behind a dashboard request, taken from a verified JWT.
 * Dashboard controllers receive it with {@code @AuthenticationPrincipal OrgPrincipal} and
 * must scope every query by {@link #organizationId()}: it is the only trusted source of
 * the caller's organization id.
 */
public record OrgPrincipal(UUID organizationId, String email) {
}
