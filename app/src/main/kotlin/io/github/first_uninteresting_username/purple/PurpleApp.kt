package io.github.first_uninteresting_username.purple

import android.app.Application

class PurpleApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.cleanHistory()
        io.github.first_uninteresting_username.purple.session.T3ExpiryJob.schedule(this)
    }
}
