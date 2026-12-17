package com.ljyh.mei.utils.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * Legacy single-choice mode, kept only so the first launch of a chain-aware build can migrate the
 * stored value. Playback itself reads `SourcePriority` from `playback/source/`.
 */
enum class AudioSourceMode(val label: String) {
    Off("关闭"),
    Lx("LX 自定义音源"),
    Unblock("解灰"),
}

val AudioSourceModeKey = stringPreferencesKey("audioSourceMode")

// The previous production path always used LX, regardless of the old test switch.
fun Preferences.audioSourceMode(): AudioSourceMode = this[AudioSourceModeKey].toEnum(AudioSourceMode.Lx)
