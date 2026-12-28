package dev.ocapp.android

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.launch

class OcappApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(this)   // needed before web_fetch reads a PDF
        container = AppContainer(this)
        // Anything still "streaming" was cut off when the process died.
        container.appScope.launch { container.repo.markStreamingInterrupted() }
        container.sync?.isOnline = { container.network.isOnline }
        // Back online → push/pull whatever changed while offline.
        container.appScope.launch {
            container.network.online.collect { if (it) { container.sync?.request(0); container.models.refresh() } }
        }
    }
}
