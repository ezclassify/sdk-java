package com.ezclassify.rest.contract;

/**
 * The resolved composition and result returned by a Context operation.
 *
 * @param <T> the operation-specific result type
 * @param resolution the single Context composition used throughout the operation
 * @param result the operation's own result
 */
public record ContextOperationResult<T>(ContextResolution resolution, T result) {}
