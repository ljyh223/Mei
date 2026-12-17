package com.ljyh.mei.playback.source

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ljyh.mei.utils.preferences.AudioSourceMode
import com.ljyh.mei.utils.preferences.audioSourceMode
import com.ljyh.mei.utils.preferences.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Playback source chain: [order] is the full sequence, [enabled] the subset that actually runs. */
data class SourcePriority(
    val order: List<SourceEntry> = DEFAULT_ORDER,
    val enabled: Set<SourceEntry> = DEFAULT_ENABLED,
    val strategy: SourceStrategy = SourceStrategy.SpeedFirst,
    /** Speed-first floor: answers below it only play when nothing better arrives. */
    val minTier: QualityTier = QualityTier.Low,
) {
    /** Enabled nodes in execution order. */
    val chain: List<SourceEntry> get() = order.filter { it in enabled }

    fun withEnabled(entry: SourceEntry, enabled: Boolean): SourcePriority =
        if (!entry.isRemovable) this
        else copy(enabled = if (enabled) this.enabled + entry else this.enabled - entry)

    /** Moves one row up or down inside the visible order; out-of-range moves keep the list as is. */
    fun withMove(from: Int, offset: Int): SourcePriority {
        val to = (from + offset).coerceIn(0, order.lastIndex)
        if (from == to) return this
        return copy(order = order.toMutableList().apply { add(to, removeAt(from)) })
    }
}

internal val DEFAULT_ORDER = listOf(SourceEntry.NetEase, SourceEntry.LxGroup, SourceEntry.Unblock)
private val DEFAULT_ENABLED = setOf(SourceEntry.NetEase, SourceEntry.LxGroup)

internal val SourcePriorityOrderKey = stringPreferencesKey("sourcePriorityOrder")
internal val SourcePriorityEnabledKey = stringPreferencesKey("sourcePriorityEnabled")
internal val SourceStrategyKey = stringPreferencesKey("sourceStrategy")
internal val SourceMinTierKey = stringPreferencesKey("sourceMinTier")

interface SourcePriorityConfigSource {
    suspend fun priority(): SourcePriority
}

/**
 * Legacy `audioSourceMode` is only read once, when no chain has been stored yet, so users who
 * never open the new setting keep the exact behaviour they had.
 */
fun Preferences.sourcePriority(): SourcePriority {
    val storedOrder = this[SourcePriorityOrderKey]
    val storedEnabled = this[SourcePriorityEnabledKey]
    if (storedOrder == null && storedEnabled == null) {
        val legacy = audioSourceMode()
        val enabled = when (legacy) {
            AudioSourceMode.Off -> setOf(SourceEntry.NetEase)
            AudioSourceMode.Lx -> setOf(SourceEntry.NetEase, SourceEntry.LxGroup)
            AudioSourceMode.Unblock -> setOf(SourceEntry.NetEase, SourceEntry.Unblock)
        }
        return SourcePriority(DEFAULT_ORDER, enabled)
    }
    val order = storedOrder?.decodeSourceEntries()?.normalizeOrder() ?: DEFAULT_ORDER
    val enabled = storedEnabled?.decodeSourceEntries()?.toSet() ?: order.toSet()
    // NetEase is the official source and is always available; drop unknown or stale names.
    return SourcePriority(
        order = order,
        enabled = enabled + SourceEntry.NetEase,
        strategy = SourceStrategy.parse(this[SourceStrategyKey]),
        minTier = QualityTier.parse(this[SourceMinTierKey]) ?: QualityTier.Low,
    )
}

/** Keeps every entry exactly once: stored order first, then anything a future version added. */
private fun List<SourceEntry>.normalizeOrder(): List<SourceEntry> =
    distinct().let { it + DEFAULT_ORDER.filterNot(it::contains) }

private fun String.decodeSourceEntries(): List<SourceEntry> =
    split(',').mapNotNull { name -> SourceEntry.entries.firstOrNull { it.name == name.trim() } }

internal fun Collection<SourceEntry>.encodeSourceEntries(): String = joinToString(",") { it.name }

@Singleton
class SourcePriorityConfigStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : SourcePriorityConfigSource {
    val priorityFlow: Flow<SourcePriority> =
        context.dataStore.data.map { it.sourcePriority() }.distinctUntilChanged()

    override suspend fun priority(): SourcePriority = priorityFlow.first()
}

/** Reads and writes the chain as one value, so order and enabled flags never disagree. */
@Composable
fun rememberSourcePriority(): MutableState<SourcePriority> {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val state = remember(context) {
        context.dataStore.data.map { it.sourcePriority() }.distinctUntilChanged()
    }.collectAsState(initial = SourcePriority())

    return remember(state, context, coroutineScope) {
        object : MutableState<SourcePriority> {
            override var value: SourcePriority
                get() = state.value
                set(value) {
                    coroutineScope.launch {
                        context.dataStore.edit { preferences ->
                            preferences[SourcePriorityOrderKey] = value.order.encodeSourceEntries()
                            preferences[SourcePriorityEnabledKey] = value.enabled.encodeSourceEntries()
                            preferences[SourceStrategyKey] = value.strategy.name
                            preferences[SourceMinTierKey] = value.minTier.name
                        }
                    }
                }

            override fun component1() = value
            override fun component2(): (SourcePriority) -> Unit = { value = it }
        }
    }
}
