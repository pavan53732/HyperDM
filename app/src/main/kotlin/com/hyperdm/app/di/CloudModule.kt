package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.features.cloud.CloudPickerDependencies
import com.hyperdm.app.features.cloud.CloudPickerResolverProvider
import com.hyperdm.app.features.linkgrabber.CloudGrabberHook
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTokenProvider
import com.hyperdm.downloads.cloud.DropboxAccessTokenSource
import com.hyperdm.downloads.cloud.DropboxHttpClientPort
import com.hyperdm.downloads.cloud.DropboxResolver
import com.hyperdm.downloads.cloud.MegaHttpClientPort
import com.hyperdm.downloads.cloud.MegaResolver
import com.hyperdm.downloads.cloud.MegaSessionSaver
import com.hyperdm.downloads.cloud.MegaSessionTokenResult
import com.hyperdm.downloads.cloud.MegaSessionTokenSource
import com.hyperdm.storage.cloud.CloudTokenRecord
import com.hyperdm.storage.cloud.CloudTokenStore
import com.hyperdm.storage.security.KeystoreSecretCipher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CloudModule {

    /**
     * Wave 12 encrypted cloud token store (W12-02): ciphertext in the app DataStore, key in
     * Android Keystore under a dedicated alias (never the AI-ranking key).
     */
    @Provides
    @Singleton
    fun cloudTokenStore(@ApplicationContext context: Context): CloudTokenStore =
        CloudTokenStore(
            context = context,
            cipher = KeystoreSecretCipher(alias = "hyperdm_cloud_tokens_key"),
        )

    @Provides
    @Singleton
    fun cloudTokenProvider(store: CloudTokenStore): CloudTokenProvider = store

    /**
     * Wave 12 Cloud Picker (W12-07) resolver registry. Dropbox and MEGA (W12-06) are wired to the
     * encrypted token store; Google Drive stays unregistered until an OAuth client id is configured
     * for the build (H4: no live credentials), so those links show the picker's honest
     * unsupported-link state instead of pretending to browse. MEGA uses its session id in
     * [CloudTokenRecord.accessToken] (tokenType "Session"), never an OAuth bearer token.
     */
    @Provides
    @Singleton
    fun cloudPickerDependencies(
        cloudTokenStore: CloudTokenStore,
        http: HttpClient,
    ): CloudPickerDependencies = CloudPickerDependencies(
        CloudPickerResolverProvider { provider ->
            when (provider) {
                CloudProvider.DROPBOX -> DropboxResolver(
                    http = DropboxHttpClientPort(http),
                    tokens = cloudTokenStore,
                    accessTokens = DropboxAccessTokenSource {
                        when (val token = cloudTokenStore.accessToken(CloudProvider.DROPBOX)) {
                            is CloudResult.Success -> token.value.accessToken
                            is CloudResult.Failure -> null
                        }
                    },
                )
                CloudProvider.GOOGLE_DRIVE -> null
                CloudProvider.MEGA -> MegaResolver(
                    http = MegaHttpClientPort(http),
                    tokens = cloudTokenStore,
                    sessionTokens = MegaSessionTokenSource {
                        when (val token = cloudTokenStore.accessToken(CloudProvider.MEGA)) {
                            is CloudResult.Success -> MegaSessionTokenResult.Available(
                                sessionId = token.value.accessToken,
                                expiresAtEpochMillis = token.value.expiresAtEpochMillis,
                            )
                            is CloudResult.Failure -> MegaSessionTokenResult.Unavailable(token.error)
                        }
                    },
                    sessionSaver = MegaSessionSaver { session ->
                        cloudTokenStore.save(
                            CloudTokenRecord(
                                provider = CloudProvider.MEGA,
                                accessToken = session.sessionId,
                                tokenType = "Session",
                                expiresAtEpochMillis = session.expiresAtEpochMillis,
                                obtainedAtEpochMillis = session.obtainedAtEpochMillis,
                                accountLabel = session.accountLabel,
                                extraSecrets = buildMap {
                                    session.userHandle?.let { put("mega.userHandle", it) }
                                },
                            ),
                        )
                    },
                )
            }
        },
    )

    /**
     * Wave 12 Link Grabber cloud expansion (W12-08): the Grabber resolves Drive/Dropbox/MEGA
     * share links through the same resolver registry as the Cloud Picker, so a cloud link pasted
     * into the Grabber becomes selectable downloads with honest non-READY states.
     */
    @Provides
    @Singleton
    fun cloudGrabberHook(cloudPickerDependencies: CloudPickerDependencies): CloudGrabberHook =
        CloudGrabberHook { provider -> cloudPickerDependencies.resolverFor(provider) }
}
