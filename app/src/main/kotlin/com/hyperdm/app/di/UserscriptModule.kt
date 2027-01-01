package com.hyperdm.app.di

import com.hyperdm.app.features.userscripts.EngineUserscriptRuntimePort
import com.hyperdm.app.features.userscripts.StoreUserscriptStoragePort
import com.hyperdm.app.features.userscripts.UserscriptRuntimePort
import com.hyperdm.app.features.userscripts.UserscriptStoragePort
import com.hyperdm.app.userscripts.runtime.AppUserscriptUpdateFetcher
import com.hyperdm.browser.userscript.UserscriptEngine
import com.hyperdm.core.network.HttpClient
import com.hyperdm.storage.userscript.SystemUserscriptClock
import com.hyperdm.storage.userscript.UserscriptStore
import com.hyperdm.storage.userscript.UserscriptUpdateRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object UserscriptModule {

    @Provides
    @Singleton
    fun userscriptUpdateRunner(
        store: UserscriptStore,
        http: HttpClient,
    ): UserscriptUpdateRunner = UserscriptUpdateRunner(
        store = store,
        fetcher = AppUserscriptUpdateFetcher(http),
        clock = SystemUserscriptClock,
    )

    /** Wave 14 userscript runtime engine (W14-03): one instance shared by the browser port bridge and the manager UI. */
    @Provides
    @Singleton
    fun userscriptEngine(): UserscriptEngine = UserscriptEngine()

    @Provides
    @Singleton
    fun userscriptRuntimePort(engine: UserscriptEngine): UserscriptRuntimePort =
        EngineUserscriptRuntimePort(engine)

    @Provides
    @Singleton
    fun userscriptStoragePort(
        store: UserscriptStore,
        updateRunner: UserscriptUpdateRunner,
    ): UserscriptStoragePort = StoreUserscriptStoragePort(store, updateRunner)
}
