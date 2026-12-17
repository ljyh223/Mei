package com.ljyh.mei.playback.source

/**
 * How the chain behaves when more than one source can answer. The order in [SourcePriority] is
 * still the tie-breaker; the strategy only decides whether quality or latency wins.
 */
enum class SourceStrategy(val label: String, val description: String) {
    SpeedFirst(
        "速度优先",
        "先返回可播放音频的音源立即播放；短时间内有多个响应时对比音质",
    ),
    QualityFirst(
        "音质优先",
        "先在音源中寻找能达到目标音质的结果，没有命中才降到下一档",
    ),
    ;

    companion object {
        fun parse(name: String?): SourceStrategy = entries.firstOrNull { it.name == name } ?: SpeedFirst
    }
}
