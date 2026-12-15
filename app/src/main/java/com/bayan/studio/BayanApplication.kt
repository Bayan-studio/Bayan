package com.bayan.studio

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.bayan.studio.data.LegacyPublisherTls
import com.bayan.studio.ui.listening.ListeningViewModel

class BayanApplication : Application() {
    private val listeningStore = ViewModelStore()

    override fun onCreate() {
        super.onCreate()
        LegacyPublisherTls.install(this)
    }

    // The player and queue have one owner shared by the activity and the playback service.
    internal val listening by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider.create(listeningStore, ViewModelProvider.AndroidViewModelFactory.getInstance(this))[
            ListeningViewModel::class,
        ]
    }
}
