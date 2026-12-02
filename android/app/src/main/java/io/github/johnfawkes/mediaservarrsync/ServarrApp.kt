package io.github.johnfawkes.mediaservarrsync

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.johnfawkes.mediaservarrsync.data.KeystoreTokenCipher
import io.github.johnfawkes.mediaservarrsync.data.Repository
import io.github.johnfawkes.mediaservarrsync.data.SessionStore
import io.github.johnfawkes.mediaservarrsync.work.Alerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The app's single object graph: kept by hand, it's small. */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob())
    val sessions = SessionStore(app, KeystoreTokenCipher())
    val repository = Repository(sessions, scope)
}

class ServarrApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Alerts.createChannel(this)
        // Keep the background failure check scheduled only while signed in
        // with alerts on.
        container.scope.launch {
            combine(container.sessions.session, container.sessions.alerts) { s, a -> s != null && a.enabled }
                .distinctUntilChanged()
                .collect { on -> if (on) Alerts.schedule(this@ServarrApp) else Alerts.cancel(this@ServarrApp) }
        }
    }

    // Artwork comes from the server's /api/v1/thumb, so images load through
    // the same OkHttp client that adds the token.
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { container.repository.httpClient })) }
            .build()
}

val android.content.Context.container: AppContainer
    get() = (applicationContext as ServarrApp).container
