package com.navier.app.core

import android.os.Process
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

object Workers {
    val heavy: ExecutorCoroutineDispatcher = Executors.newFixedThreadPool(2) { task ->
        thread(start = false, isDaemon = true, name = "navier-heavy") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }
    }.asCoroutineDispatcher()
}
