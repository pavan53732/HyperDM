package com.hyperdm.app.ui.theme

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import com.hyperdm.app.R

/**
 * Five selectable launcher icons backed by `activity-alias` entries (2.21.6, W18).
 *
 * The real `.MainActivity` component is NEVER disabled, so in-app explicit Intents (shortcuts,
 * Quick Settings tiles, notification PendingIntents) always resolve. Only the five launcher
 * aliases are toggled, and the new alias is enabled before the old ones are disabled so the app
 * never vanishes from the home screen mid-switch.
 */
enum class LauncherIconOption(
    val id: String,
    @StringRes val labelRes: Int,
    val aliasClassName: String,
    val iconRes: Int,
    val previewColor: Long,
) {
    DEFAULT(
        id = "default",
        labelRes = R.string.w10_icon_default,
        aliasClassName = "com.hyperdm.app.LauncherDefault",
        iconRes = R.mipmap.ic_launcher,
        previewColor = 0xFF5E35B1L,
    ),
    MIDNIGHT(
        id = "midnight",
        labelRes = R.string.w10_icon_midnight,
        aliasClassName = "com.hyperdm.app.LauncherMidnight",
        iconRes = R.mipmap.ic_launcher_midnight,
        previewColor = 0xFF1B1F3BL,
    ),
    OCEAN(
        id = "ocean",
        labelRes = R.string.w10_icon_ocean,
        aliasClassName = "com.hyperdm.app.LauncherOcean",
        iconRes = R.mipmap.ic_launcher_ocean,
        previewColor = 0xFF00696DL,
    ),
    EMBER(
        id = "ember",
        labelRes = R.string.w10_icon_ember,
        aliasClassName = "com.hyperdm.app.LauncherEmber",
        iconRes = R.mipmap.ic_launcher_ember,
        previewColor = 0xFFB23C17L,
    ),
    FOREST(
        id = "forest",
        labelRes = R.string.w10_icon_forest,
        aliasClassName = "com.hyperdm.app.LauncherForest",
        iconRes = R.mipmap.ic_launcher_forest,
        previewColor = 0xFF1B5E20L,
    );

    companion object {
        const val DEFAULT_ID = "default"

        fun fromId(id: String?): LauncherIconOption =
            entries.firstOrNull { it.id == id } ?: DEFAULT

        /** Pure alias enable/disable plan: enable selected first, then disable the rest. */
        fun switchPlan(selectedId: String): Pair<List<String>, List<String>> {
            val selected = fromId(selectedId)
            val toEnable = listOf(selected.aliasClassName)
            val toDisable = entries.filter { it != selected }.map { it.aliasClassName }
            return toEnable to toDisable
        }
    }
}

object LauncherIconManager {

    /**
     * Switches the active launcher alias and persists the choice. Returns true when the new
     * alias could be enabled (best-effort on launcher quirks); on failure leaves previous state.
     */
    fun apply(context: Context, iconId: String): Boolean {
        val option = LauncherIconOption.fromId(iconId)
        val pm = context.packageManager
        val flags = PackageManager.DONT_KILL_APP
        val (toEnable, toDisable) = LauncherIconOption.switchPlan(option.id)

        val enabledOk = runCatching {
            pm.setComponentEnabledSetting(
                ComponentName(context.packageName, toEnable.first()),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                flags,
            )
        }.isSuccess
        if (!enabledOk) return false

        var disableFailed = false
        for (className in toDisable) {
            runCatching {
                pm.setComponentEnabledSetting(
                    ComponentName(context.packageName, className),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    flags,
                )
            }.onFailure { disableFailed = true }
        }
        // If disabling others failed, roll back the new alias to avoid duplicate launcher icons.
        if (disableFailed) {
            runCatching {
                pm.setComponentEnabledSetting(
                    ComponentName(context.packageName, toEnable.first()),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    flags,
                )
            }
            return false
        }

        ThemeSettingsStore.of(context).setAppIconId(option.id)
        updateTaskDescription(context, option)
        return true
    }

    /** Updates the Recents card icon and label to reflect the active icon choice (2.23.13). */
    fun updateTaskDescription(context: Context, option: LauncherIconOption = ThemeSettingsStore.current(context).let { LauncherIconOption.fromId(it.appIconId) }) {
        runCatching {
            val description = ActivityManager.TaskDescription.Builder()
                .setLabel(context.getString(R.string.app_name))
                .setIcon(option.iconRes)
                .build()
            val activity = context.findActivityOrNull()
            if (activity != null) {
                activity.setTaskDescription(description)
            }
        }
    }

    private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
        is Activity -> this
        is android.content.ContextWrapper -> baseContext.findActivityOrNull()
        else -> null
    }
}
