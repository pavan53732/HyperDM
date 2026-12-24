package com.hyperdm.storage.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Durable per-site protection record; enums are stored by name. */
@Entity(tableName = "site_controls")
data class SiteControlEntity(
    @PrimaryKey val site: String,
    val protectionLevel: String,
    val networkFilteringEnabled: Boolean,
    val cosmeticRulesEnabled: Boolean,
    val overlayNeutralizationEnabled: Boolean,
    val javascript: String,
    val cookies: String,
    val notifications: String,
    val saveDataEnabled: Boolean? = null,
    val webRtcBlocked: Boolean? = null,
    val cameraPermission: String? = null,
    val microphonePermission: String? = null,
    val locationPermission: String? = null,
    val externalAppPermission: String? = null,
)

/** Durable trusted-activation popup exception keyed by its exact source/destination pair. */
@Entity(tableName = "popup_exceptions", primaryKeys = ["sourceSite", "destinationOrigin"])
data class PopupExceptionEntity(
    val sourceSite: String,
    val destinationOrigin: String,
)
