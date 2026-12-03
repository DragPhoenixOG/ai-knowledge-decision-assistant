package com.assistant.tenant;

import java.util.UUID;

/** The organization behind a valid public assistant token. */
public record ResolvedAssistant(UUID assistantId, UUID organizationId, String organizationName) {
}
