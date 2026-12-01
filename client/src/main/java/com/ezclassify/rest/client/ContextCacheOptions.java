package com.ezclassify.rest.client;

/**
 * Response-cache choice for one Context binding.
 *
 * @param disableCache send every operation to the server, including the normally cached ones;
 *     access decisions are always sent to the server. The Context description and the scheme reads
 *     are connection state, not operation answers, and are held either way
 */
public record ContextCacheOptions(boolean disableCache) {
  /**
   * Use bounded scheme caching.
   *
   * @return the default cache choice
   */
  public static ContextCacheOptions defaults() {
    return new ContextCacheOptions(false);
  }
}
