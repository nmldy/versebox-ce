// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors
package io.a10vm.core

import android.content.Context

/*
 * Process-wide singleton holder keyed by the Application instance.
 * Production has exactly one Application, so a cached value is never rebuilt there.
 * Robolectric gives every test method a fresh Application and temp directory; a cache
 * that outlives it keeps reading a deleted directory, which fails only when several
 * tests share one JVM.
 *
 * Threading note — the cached instance is published through a single volatile
 * reference to an immutable holder. This is deliberate: storing (owner, value)
 * as two separate volatile fields admits a legal JMM interleaving where a
 * reader observes a fresh `owner` but a stale `value` (only the store-to-store
 * order is guaranteed, not the read-to-store order across threads). In that
 * case a naive fast path could return the *previous* Application's instance
 * to the new Application — precisely the stale-cache failure mode this class
 * is meant to prevent. Packing both into one immutable holder removes that
 * window entirely.
 */
class ApplicationSingleton<T : Any>(private val create: (Context) -> T) {
    /**
     * Immutable pair: [owner] and [value] are published together as a single
     * reference, so a reader can never observe a mismatched pair.
     */
    private class Cached<T>(val owner: Context, val value: T)

    @Volatile private var cached: Cached<T>? = null

    fun of(context: Context): T {
        val app = context.applicationContext

        // Fast path: one volatile read of a fully-consistent pair.
        val snapshot = cached
        if (snapshot != null && snapshot.owner === app) return snapshot.value

        // Slow path: at most one creator per Application instance. Re-checks
        // under the lock so that a racing writer's freshly published pair is
        // reused instead of being duplicated. If `create(app)` throws, the
        // cached pair is left untouched and the next call retries cleanly.
        return synchronized(this) {
            val current = cached
            if (current != null && current.owner === app) current.value
            else create(app).also { cached = Cached(app, it) }
        }
    }
}
