package com.allfiles.app

import android.app.Application
import com.allfiles.app.auth.AuthRepository
import com.allfiles.app.notify.Announcements
import com.allfiles.app.notify.Notifications
import com.allfiles.app.notify.TipsWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.svg.SvgDecoder
import android.content.Context
import androidx.room.Room
import com.allfiles.app.data.AppDatabase
import com.allfiles.app.data.RecentsRepository
import com.allfiles.app.data.SettingsRepository
import com.allfiles.app.files.FileAccess

class AllFilesApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // The PDF viewer renders in a separate, locked-down helper process (androidx.pdf's PdfDocumentService), and
        // Android runs this onCreate there too. That process may not use notifications, the database, etc., so
        // setting them up there crashed it and PDFs never loaded. Only set up the app in the main process.
        if (android.os.Process.isIsolated() || getProcessName() != packageName) return
        // Apache POI (Office files) reads XML through StAX; Android has none built in, so point POI's
        // shaded StAX API at the Aalto parser bundled in the POI jar.
        System.setProperty("org.apache.poi.javax.xml.stream.XMLInputFactory", "com.fasterxml.aalto.stax.InputFactoryImpl")
        System.setProperty("org.apache.poi.javax.xml.stream.XMLOutputFactory", "com.fasterxml.aalto.stax.OutputFactoryImpl")
        System.setProperty("org.apache.poi.javax.xml.stream.XMLEventFactory", "com.fasterxml.aalto.stax.EventFactoryImpl")
        container = AppContainer(this)
        Notifications.createChannels(this)
        TipsWorker.schedule(this)
        if (container.updater.configured) com.allfiles.app.update.UpdateWorker.schedule(this)
        container.appScope.launch { Announcements.sync(this@AllFilesApp) }
        // Private mode leaves nothing behind, and no plain copy of a secret file stays after the app was closed.
        container.appScope.launch {
            runCatching { container.recents.dropHidden() }
            runCatching { container.vault.closeAllOpen() }
        }
        com.allfiles.app.ui.organize.LockSession.install()
        com.allfiles.app.data.TrashWorker.schedule(this)
        com.allfiles.app.data.LibraryIndexWorker.schedule(this)
    }

    /** Coil image loader that also understands animated GIF/WebP and SVG. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(AnimatedImageDecoder.Factory())
            add(SvgDecoder.Factory())
        }
        .build()
}

/** Simple manual dependency container (the app is small enough not to need a DI library). */
class AppContainer(context: Context) {
    val database: AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, "allfiles.db")
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
    val fileAccess = FileAccess(context)
    val recents = RecentsRepository(context, database.recentDao(), fileAccess, database.organizeDao())
    val organize = database.organizeDao()
    val library = com.allfiles.app.data.LibraryRepository(context, database.libraryDao(), database.organizeDao())
    val trash = com.allfiles.app.data.TrashRepository(context, database.trashDao())
    val vault = com.allfiles.app.data.VaultRepository(context, database.vaultDao())
    val settings = SettingsRepository(context)
    val auth = AuthRepository(context)
    val updater = com.allfiles.app.update.Updater(context)

    /** For short background jobs that must outlive a screen (e.g. topic subscriptions). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

val Context.appContainer: AppContainer get() = (applicationContext as AllFilesApp).container
