package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.browser.HttpSuggestFetcher
import com.hyperdm.app.downloads.AndroidNetworkStatus
import com.hyperdm.app.settings.ai.AiRankingConnectionTester
import com.hyperdm.app.settings.ai.AiRankingTester
import com.hyperdm.app.settings.ai.DefaultAiEndpointCaller
import com.hyperdm.browser.search.SuggestFetcher
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.core.preferences.CredentialFingerprinter
import com.hyperdm.downloads.NetworkStatus
import com.hyperdm.storage.preferences.DataStoreAiRankingPreferences
import com.hyperdm.storage.security.KeystoreSecretCipher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun httpClient(): HttpClient = HttpClient(
        // Release builds fail closed against loopback/private destinations; debug builds keep
        // reaching the local FixtureServer on 127.0.0.1.
        blockPrivateAddresses = !com.hyperdm.app.BuildConfig.DEBUG,
    )

    @Provides
    @Singleton
    fun networkStatus(@ApplicationContext context: Context): NetworkStatus =
        AndroidNetworkStatus(context)

    @Provides
    @Singleton
    fun suggestFetcher(): SuggestFetcher =
        HttpSuggestFetcher(HttpClient(blockPrivateAddresses = true))

    @Provides
    @Singleton
    fun aiRankingStore(@ApplicationContext context: Context): DataStoreAiRankingPreferences =
        DataStoreAiRankingPreferences(context, KeystoreSecretCipher())

    @Provides
    @Singleton
    fun aiRankingPreferences(store: DataStoreAiRankingPreferences): AiRankingPreferencesProvider = store

    @Provides
    @Singleton
    fun aiRankingFingerprinter(store: DataStoreAiRankingPreferences): CredentialFingerprinter =
        store.fingerprinter

    @Provides
    @Singleton
    fun aiRankingTester(http: HttpClient): AiRankingTester = AiRankingConnectionTester(
        caller = DefaultAiEndpointCaller(
            client = HttpClient(blockPrivateAddresses = true),
            localAiClient = http,
        ),
    )
}
