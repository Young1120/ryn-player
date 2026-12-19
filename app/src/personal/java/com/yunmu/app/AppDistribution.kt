package com.yunmu.app

/**
 * 自用版分发标记。
 *
 * 不再只播种包内 default_playlist.m3u（一次性本地文件，之后无上游可拉）：
 * 自用版订阅以下 5 个上游源地址存为普通订阅源，打开 App 时走现有
 * refresh()（MainActivity 启动时调一次，无定时器）拉取一次、合并去重；
 * 任一源失败跳过、本地旧频道留着兜底。包内 default_playlist.m3u 只在
 * 5 个上游源全挂、且当前一个订阅都没有时才播种作离线兜底。
 */
object AppDistribution {
    const val HAS_DEFAULT_SOURCE = true
    const val EDITION_LABEL = "自用版"

    /** 自用版上游订阅源（名称 to 地址）：打开 App 时逐个预检、通过的入库 */
    val UPSTREAM_SOURCES: List<Pair<String, String>> = listOf(
        "vbskycn iptv4" to "https://live.zbds.top/tv/iptv4.m3u",
        "best-fan 全量" to "https://cdn.jsdelivr.net/gh/best-fan/iptv-sources@main/cn_all_status.m3u8",
        "akiralereal 真4K" to "https://cdn.jsdelivr.net/gh/akiralereal/iptv@main/IPTV.m3u",
        "CNTV-V4" to "https://peterhchina.github.io/iptv/CNTV-V4.m3u",
        "DailyIPTV tier_a" to "https://raw.githubusercontent.com/mymsnn/DailyIPTV/main/outputs/tier_a.m3u"
    )
}
