package com.lilyroksanne.mon

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object AutomaticWork {
    private const val MIN_FREE_BYTES = 128L * 1024 * 1024
    private val slot = Mutex()

    suspend fun <T> tryRun(context: Context, action: suspend () -> T): T? {
        if (!slot.tryLock()) return null
        try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(memory)
            if (memory.lowMemory || memory.availMem < maxOf(memory.threshold, MIN_FREE_BYTES)) return null
            return action()
        } finally {
            slot.unlock()
        }
    }

    suspend fun <T> runRequested(action: suspend () -> T): T = slot.withLock { action() }
}
