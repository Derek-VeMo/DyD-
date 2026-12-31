package com.example

import android.app.Application
import com.example.data.local.AppDatabase
import com.example.data.local.SettingsDataStore
import com.example.data.remote.ExtractionRulesManager
import com.example.data.remote.MediaRepository
import com.example.data.updater.AppUpdater

class AppContainer(application: Application) {
    val database: AppDatabase by lazy { AppDatabase.getInstance(application) }
    val settingsDataStore: SettingsDataStore by lazy { SettingsDataStore(application) }
    val rulesManager: ExtractionRulesManager by lazy { ExtractionRulesManager(application) }
    val mediaRepository: MediaRepository by lazy {
        MediaRepository(application, database.downloadTaskDao(), rulesManager)
    }
    val appUpdater: AppUpdater by lazy { AppUpdater(application) }
}

class PulsoApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
