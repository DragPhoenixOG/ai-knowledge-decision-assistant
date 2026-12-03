package com.assistant.common;

/**
 * The one error shape every endpoint returns: a stable machine-readable code plus a
 * human-readable message. Never carries stack traces or upstream (AWS, SQL) internals.
 */
public record ApiError(String error, String message) {
}
