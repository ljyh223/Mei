package com.ljyh.mei.playback.source

/**
 * A node of the playback source chain. The stored order decides which node runs first;
 * a node that is not enabled is simply skipped.
 *
 * A per-script node would need a data-carrying hierarchy instead of an enum, because
 * only enum names are persisted here.
 */
enum class SourceEntry(val label: String) {
    NetEase("网易云"),
    LxGroup("LX 自定义音源组"),
    Unblock("解灰"),
    ;

    /** NetEase is the official source: it always stays in the chain and cannot be disabled. */
    val isRemovable: Boolean get() = this != NetEase
}
