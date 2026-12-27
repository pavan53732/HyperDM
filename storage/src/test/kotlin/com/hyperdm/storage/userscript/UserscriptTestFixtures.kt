package com.hyperdm.storage.userscript

/** Synthetic userscript sources and timestamps shared by the W14-04 JVM tests. */
internal object UserscriptFixtures {

    const val T0: Long = 1_700_000_000_000L
    const val DAY: Long = UserscriptUpdateScheduler.DAILY_INTERVAL_MS
    const val UPDATE_URL: String = "https://example.com/scripts/test.user.js"

    fun scriptSource(
        name: String = "Test Script",
        namespace: String = "hyperdm-test",
        version: String = "1.0.0",
        description: String = "Storage test script",
        author: String = "tester",
        matches: List<String> = listOf("https://example.com/*"),
        excludes: List<String> = emptyList(),
        excludeMatches: List<String> = emptyList(),
        includes: List<String> = emptyList(),
        grants: List<String> = listOf("GM_setValue"),
        connects: List<String> = emptyList(),
        requires: List<String> = emptyList(),
        resources: List<Pair<String, String>> = emptyList(),
        runAt: String? = "document-end",
        noFrames: Boolean = false,
        updateUrl: String? = null,
        downloadUrl: String? = null,
    ): String = buildString {
        appendLine("// ==UserScript==")
        appendLine("// @name         $name")
        appendLine("// @namespace    $namespace")
        appendLine("// @version      $version")
        appendLine("// @description  $description")
        appendLine("// @author       $author")
        matches.forEach { appendLine("// @match        $it") }
        includes.forEach { appendLine("// @include      $it") }
        excludeMatches.forEach { appendLine("// @exclude-match $it") }
        excludes.forEach { appendLine("// @exclude      $it") }
        grants.forEach { appendLine("// @grant        $it") }
        connects.forEach { appendLine("// @connect      $it") }
        requires.forEach { appendLine("// @require      $it") }
        resources.forEach { (resourceName, url) -> appendLine("// @resource     $resourceName $url") }
        if (runAt != null) appendLine("// @run-at       $runAt")
        if (noFrames) appendLine("// @noframes")
        if (updateUrl != null) appendLine("// @updateURL    $updateUrl")
        if (downloadUrl != null) appendLine("// @downloadURL  $downloadUrl")
        appendLine("// ==/UserScript==")
        appendLine("(function () { 'use strict'; })();")
    }
}
