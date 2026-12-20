package com.lilyroksanne.mon

import android.content.Context
import androidx.lifecycle.AndroidViewModel
import android.app.Application
import com.lilyroksanne.mon.data.db.MemoryRepository

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val memoryRepo by lazy { MemoryRepository(application) }
    internal val state by lazy { MonStateStore.get(application) }
    private val player = lazy {
        LocalMp3Player(application, application.getSharedPreferences("MonMp3", Context.MODE_PRIVATE), state)
    }
    internal val music by player

    override fun onCleared() {
        if (player.isInitialized()) music.close()
    }
}
