package com.ryn.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope

/**
 * 分发钩子：首次启动播种。
 *
 * 公开版实现为空操作：不内置任何默认订阅源、不写订阅表；
 * 首次打开引导用户自加订阅。
 * 其他分发的播种实现由对应 flavor 源码集提供（不在仓库中）。
 */
object AppDistribution {
    @Suppress("UNUSED_PARAMETER")
    fun seedOnFirstLaunch(state: AppState, context: Context, scope: CoroutineScope) {
        // 公开版无播种。
    }
}
