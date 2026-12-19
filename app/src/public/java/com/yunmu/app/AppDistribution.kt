package com.yunmu.app

/** 公开版分发标记：不内置任何默认订阅源，首次打开引导用户自加订阅。 */
object AppDistribution {
    const val HAS_DEFAULT_SOURCE = false
    const val EDITION_LABEL = "公开版"

    /** 公开版无上游订阅源 */
    val UPSTREAM_SOURCES: List<Pair<String, String>> = emptyList()
}
