package com.ljyh.mei.playback.source

import kotlinx.coroutines.CancellationException
import timber.log.Timber
import javax.inject.Singleton

/**
 * Strictly walks the configured chain and returns the first node that produces a playable stream.
 * Each provider already validated its own audio, so nothing is re-probed here.
 *
 * A node failure only moves on to the next node; cancellation is never swallowed.
 */
@Singleton
class PrioritySourceResolver(
    private val providers: Map<SourceEntry, SourceProvider>,
    private val config: SourcePriorityConfigSource,
) {

    suspend fun resolve(request: SourceRequest): SourceCandidate? {
        for (entry in config.priority().chain) {
            if (entry in request.skip) continue
            val provider = providers[entry] ?: continue
            val candidate = try {
                provider.resolve(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Never put signed URLs or script code into logs.
                Timber.tag("AudioSource").w("Source %s failed: %s", entry.name, error.javaClass.simpleName)
                null
            }
            if (candidate != null) return candidate
        }
        return null
    }
}
