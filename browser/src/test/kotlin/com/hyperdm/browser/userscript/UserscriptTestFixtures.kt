package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptHeaderParser
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptParseResult

/**
 * Shared fixtures for the userscript runtime tests.
 *
 * Manifest objects are built through the real W14-01 [UserscriptHeaderParser] so the tests
 * exercise the same metadata normalisation the app uses; no test hand-builds a manifest.
 */
internal object UserscriptTestFixtures {
    /** Wraps `@directive` lines into a complete script source with a metadata header. */
    fun source(vararg directives: String): String = buildString {
        append("// ==UserScript==\n")
        for (directive in directives) append("// ").append(directive).append('\n')
        append("// ==/UserScript==\n")
        append("(function () { 'use strict'; })();\n")
    }

    /** Parses a `@directive` list into a validated W14-01 manifest. */
    fun manifest(vararg directives: String): UserscriptManifest {
        val parsed = UserscriptHeaderParser.parse(source(*directives))
        return when (parsed) {
            is UserscriptParseResult.Success -> parsed.manifest
            is UserscriptParseResult.Failure -> throw IllegalArgumentException(
                "fixture header rejected: " + parsed.errors.joinToString { "${it.code}@${it.line}" },
            )
        }
    }

    /** A gate with the given storage quota. */
    fun gate(quota: GmStorageQuota = GmStorageQuota()): GmPermissionGate =
        GmPermissionGate(GmGatePolicy(storageQuota = quota))

    /** A gate with the strict default policy. */
    fun defaultGate(): GmPermissionGate = GmPermissionGate.DEFAULT

    /** Standard header for a script granted the given APIs and matching every URL. */
    fun header(
        name: String,
        vararg grants: String,
        matches: List<String> = listOf("*://*/*"),
        runAt: String? = null,
        extra: List<String> = emptyList(),
    ): List<String> {
        val lines = ArrayList<String>()
        lines.add("@name $name")
        lines.add("@namespace hyperdm-test")
        lines.add("@version 1.0.0")
        for (match in matches) lines.add("@match $match")
        for (grant in grants) lines.add("@grant $grant")
        if (runAt != null) lines.add("@run-at $runAt")
        lines.addAll(extra)
        return lines
    }

    /** Installs [source] as [scriptId] on [engine] and fails the test when rejected. */
    fun install(engine: UserscriptEngine, scriptId: String, source: String): UserscriptManifest {
        val manifest = manifestFrom(source)
        val result = engine.install(scriptId, source, manifest)
        require(result is UserscriptInstallResult.Success) { "install rejected: $result" }
        return manifest
    }

    /** Parses the manifest of a complete script source. */
    fun manifestFrom(source: String): UserscriptManifest {
        val parsed = UserscriptHeaderParser.parse(source)
        return when (parsed) {
            is UserscriptParseResult.Success -> parsed.manifest
            is UserscriptParseResult.Failure -> throw IllegalArgumentException(
                "source header rejected: " + parsed.errors.joinToString { "${it.code}@${it.line}" },
            )
        }
    }

    /** Builds an inject command list for [sessionId] with the standard host options. */
    fun injection(
        session: UserscriptSession,
        engine: UserscriptEngine,
        scriptId: String,
        lateAttach: Boolean = false,
    ): UserscriptInjection? {
        val record = engine.store.get(scriptId) ?: return null
        return engine.buildInjection(session, record, lateAttach)
    }
}
