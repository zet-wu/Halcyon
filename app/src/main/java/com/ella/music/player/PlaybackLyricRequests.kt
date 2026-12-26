package com.ella.music.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Per-song force-refresh requests. [revisions] contains only pending requests: a newer request for
 * the same song replaces the old revision, and acknowledging the current revision consumes it.
 */
internal class PlaybackLyricRequests {
    private val lock = Any()
    private var lastRevision = 0L
    private val mutableRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())

    val revisions: StateFlow<Map<String, Long>> = mutableRevisions.asStateFlow()

    fun request(key: String) {
        synchronized(lock) {
            lastRevision += 1
            mutableRevisions.value = mutableRevisions.value + (key to lastRevision)
        }
    }

    fun acknowledge(key: String, revision: Long) {
        synchronized(lock) {
            val pending = mutableRevisions.value
            if (pending[key] != revision) return
            mutableRevisions.value = pending - key
        }
    }

    fun clear() {
        synchronized(lock) {
            if (mutableRevisions.value.isNotEmpty()) {
                mutableRevisions.value = emptyMap()
            }
        }
    }
}
