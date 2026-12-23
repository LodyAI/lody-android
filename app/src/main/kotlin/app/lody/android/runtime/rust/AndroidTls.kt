package app.lody.android.runtime.rust

import android.app.Application
import android.content.Context

/** Supply the application class loader only when the opted-in Rust runtime loads. */
internal object AndroidTls {
    private lateinit var application: Application

    fun attach(app: Application) {
        application = app
    }

    fun initializeClients(): Boolean {
        initialize(application)
        return initializeStreams(application)
    }

    @JvmStatic private external fun initialize(context: Context)
    @JvmStatic private external fun initializeStreams(context: Context): Boolean
}
