package com.hyperdm.testing

import java.io.File
import java.io.IOException

/**
 * Helper for GeckoView's loopback DNS configuration used by the instrumentation
 * harness.
 *
 * The project docs require the debuggable test build to provide
 * `/data/local/tmp/$PACKAGE-geckoview-config.yaml` before `GeckoRuntime` starts:
 *
 * ```yaml
 * prefs:
 *   network.dns.localDomains: "player.media.test,cdn.media.test,jump.redirect.test,files.delivery.test"
 * ```
 *
 * This lets the four fixture authorities resolve to the loopback server without
 * touching real DNS. Release builds disable the file via
 * `GeckoRuntimeSettings.Builder.configFilePath("")`.
 */
object GeckoDebugConfig {

    /** YAML body for the GeckoView debug configuration file. */
    fun localDomainsYaml(hosts: List<String> = FixtureHosts.ALL_HOSTS): String {
        check(hosts.isNotEmpty()) { "at least one loopback host is required" }
        val csv = hosts
            .distinct()
            .joinToString(",") { it.trim().lowercase() }
        return "prefs:\n  network.dns.localDomains: \"$csv\"\n"
    }

    /**
     * Writes the GeckoView debug config to `/data/local/tmp/$packageName-geckoview-config.yaml`.
     *
     * Intended for device-only harness code; no-op-safe by failing loudly (throwing
     * [IOException]) when the filesystem is not writable. Alternatively the harness
     * may `adb push` the YAML from [localDomainsYaml] before starting GeckoRuntime.
     */
    @Throws(IOException::class)
    fun writeForPackage(packageName: String, hosts: List<String> = FixtureHosts.ALL_HOSTS): File {
        val file = File("/data/local/tmp/$packageName-geckoview-config.yaml")
        file.writeText(localDomainsYaml(hosts), Charsets.UTF_8)
        return file
    }
}
