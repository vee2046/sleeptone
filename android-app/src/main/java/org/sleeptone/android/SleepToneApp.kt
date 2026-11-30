package org.sleeptone.android

import android.app.Application
import org.sleeptone.android.data.SleepDatabase

/**
 * 应用入口。
 *
 * 这里只做一件事：把数据库实例挂起来。全局唯一，没有 DI 框架——
 * 开源项目要降低的第一道门槛是「别人 clone 下来能不能编过」。
 */
class SleepToneApp : Application() {

    val database: SleepDatabase by lazy { SleepDatabase.get(this) }
}
