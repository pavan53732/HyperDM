package com.hyperdm.app.sdk

import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Process
import com.hyperdm.core.sdk.SdkResultCode

/**
 * Snapshot of one caller identity used by [SdkPermissionGate].
 *
 * The snapshot is deliberately plain data so the authorization rules are pure JVM logic and can
 * be exercised without an Android runtime. [AndroidSdkCallerInspector] fills it from the binder
 * identity, [PackageManager] and the signature-level bind permission.
 */
data class SdkCallerSnapshot(
    /** Linux uid of the caller (the binder `sendingUid` for messages, the calling uid on direct entry). */
    val uid: Int,
    /** The uid of the HyperDM process handling the call. */
    val ownUid: Int,
    /** The HyperDM application package name. */
    val ownPackage: String,
    /** Packages installed under [uid]; empty when the uid owns no package. */
    val packageNames: List<String>,
    /** True when [SdkPermissionGate.PERMISSION_NAME] is granted to the caller. */
    val permissionGranted: Boolean,
    /** True when a package under [uid] is signed with the same certificate as [ownPackage]. */
    val signatureMatches: Boolean,
)

/** Reads the identity of the current or a stored binder caller. */
interface SdkCallerInspector {

    /** Snapshot for the process that is currently calling into the service. */
    fun currentCaller(): SdkCallerSnapshot

    /** Snapshot for a previously observed caller uid, used to re-check subscribers before dispatch. */
    fun callerForUid(uid: Int): SdkCallerSnapshot
}

/**
 * Live [SdkCallerInspector] backed by binder identity, [PackageManager] and the signature-level
 * [SdkPermissionGate.PERMISSION_NAME] permission.
 */
class AndroidSdkCallerInspector(context: Context) : SdkCallerInspector {

    private val appContext: Context = context.applicationContext ?: context

    override fun currentCaller(): SdkCallerSnapshot =
        snapshotFor(uid = Binder.getCallingUid(), useContextPermission = true)

    override fun callerForUid(uid: Int): SdkCallerSnapshot =
        snapshotFor(uid = uid, useContextPermission = false)

    private fun snapshotFor(uid: Int, useContextPermission: Boolean): SdkCallerSnapshot {
        val packageManager = appContext.packageManager
        val ownPackage = appContext.packageName
        val packages = runCatching {
            packageManager.getPackagesForUid(uid)?.filter { it.isNotBlank() }?.toList().orEmpty()
        }.getOrDefault(emptyList())
        val permissionGranted = if (useContextPermission) {
            appContext.checkCallingOrSelfPermission(SdkPermissionGate.PERMISSION_NAME) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            packages.any { packageName -> hasPermission(packageManager, packageName) }
        }
        val signatureMatches = packages.any { packageName ->
            packageName == ownPackage || sameSignature(packageManager, ownPackage, packageName)
        }
        return SdkCallerSnapshot(
            uid = uid,
            ownUid = Process.myUid(),
            ownPackage = ownPackage,
            packageNames = packages,
            permissionGranted = permissionGranted,
            signatureMatches = signatureMatches,
        )
    }

    private fun hasPermission(packageManager: PackageManager, packageName: String): Boolean =
        runCatching {
            packageManager.checkPermission(SdkPermissionGate.PERMISSION_NAME, packageName) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun sameSignature(
        packageManager: PackageManager,
        ownPackage: String,
        packageName: String,
    ): Boolean = runCatching {
        packageManager.checkSignatures(ownPackage, packageName) == PackageManager.SIGNATURE_MATCH
    }.getOrDefault(false)
}

/**
 * Caller authorization verdict: the typed result code plus the uid that was evaluated.
 *
 * [code] is [SdkResultCode.OK] only for an authorized caller. Every refusal maps to one of the
 * W15-01 contract codes: [SdkResultCode.PERMISSION_DENIED] when the caller's uid exists but does
 * not hold [PERMISSION_NAME], and [SdkResultCode.CALLER_NOT_AUTHORIZED] when the caller cannot be
 * identified, is a privileged non-application uid, or lacks the matching signing certificate.
 */
data class SdkCallerDecision(
    val code: SdkResultCode,
    val uid: Int,
) {
    val isAuthorized: Boolean get() = code == SdkResultCode.OK
}

/**
 * Runtime caller gate for the HyperDM Downloader SDK bound service (`1DM_COMPLETE_FEATURE_CAPTURE`
 * 2.23.11, H7 security-critical).
 *
 * Enforcement is layered:
 *
 * 1. **Manifest (bind time).** The service is declared with
 *    `android:permission="com.hyperdm.app.permission.BIND_HYPERDM_SDK"`, a
 *    `protectionLevel="signature"` permission. ActivityManager refuses to bind any app that does
 *    not hold it, before [HyperDmSdkService.onBind] runs.
 * 2. **Runtime (every call and every delivery).** [HyperDmSdkService] calls [authorizeUid] with the
 *    uid the framework records on each request (`Message.sendingUid`) and again with the stored
 *    subscriber uid before every progress tick. Holding the signature permission alone is not
 *    enough: the caller's package must also be signed with the HyperDM certificate (guards against
 *    a permission granted out of band) and must resolve to a real application uid.
 * 3. **Bind entry.** [authorizeBindEntry] accepts the platform-proxied bind call
 *    ([SYSTEM_UID], where ActivityManager already checked the manifest permission) and the
 *    HyperDM process itself; a direct application caller must pass the full caller gate.
 *
 * The same uid inside the HyperDM sandbox is trusted, which keeps in-app callers working without
 * a permission round-trip.
 */
class SdkPermissionGate(
    private val inspector: SdkCallerInspector,
) {

    /** Snapshot of the caller currently invoking the service, or `null` when it cannot be read. */
    fun currentCallerSnapshot(): SdkCallerSnapshot? = runCatching { inspector.currentCaller() }.getOrNull()

    /**
     * Authorizes the process that is invoking the service right now (direct binder entry). Prefer
     * [authorizeUid] with the framework-recorded `sendingUid` for asynchronous Messenger requests.
     */
    fun authorizeCaller(): SdkCallerDecision {
        val snapshot = runCatching { inspector.currentCaller() }.getOrNull()
            ?: return SdkCallerDecision(SdkResultCode.CALLER_NOT_AUTHORIZED, UNKNOWN_UID)
        return SdkCallerDecision(decide(snapshot), snapshot.uid)
    }

    /** Authorizes a caller by uid; used for every SDK request and before every progress dispatch. */
    fun authorizeUid(uid: Int): SdkCallerDecision {
        if (uid < 0) return SdkCallerDecision(SdkResultCode.CALLER_NOT_AUTHORIZED, uid)
        val snapshot = runCatching { inspector.callerForUid(uid) }.getOrNull()
            ?: return SdkCallerDecision(SdkResultCode.CALLER_NOT_AUTHORIZED, uid)
        return SdkCallerDecision(decide(snapshot), uid)
    }

    /**
     * Decides whether [HyperDmSdkService.onBind] may hand out the SDK binder. A bind call routed
     * through ActivityManager arrives with [SYSTEM_UID] and has already passed the manifest
     * permission check; anything else is evaluated as a direct caller.
     */
    fun authorizeBindEntry(): SdkCallerDecision {
        val snapshot = runCatching { inspector.currentCaller() }.getOrNull()
            ?: return SdkCallerDecision(SdkResultCode.CALLER_NOT_AUTHORIZED, UNKNOWN_UID)
        if (snapshot.uid == SYSTEM_UID) return SdkCallerDecision(SdkResultCode.OK, snapshot.uid)
        return SdkCallerDecision(decide(snapshot), snapshot.uid)
    }

    companion object {
        /** Signature-level permission declared by HyperDM and enforced on the service element. */
        const val PERMISSION_NAME: String = "com.hyperdm.app.permission.BIND_HYPERDM_SDK"

        /** Linux uid of the ActivityManager system server that proxies bind requests. */
        const val SYSTEM_UID: Int = 1000

        /** Lowest uid that can belong to an installed application (`FIRST_APPLICATION_UID`). */
        const val FIRST_APPLICATION_UID: Int = 10_000

        private const val UNKNOWN_UID: Int = -1

        /**
         * Pure authorization rule over one [SdkCallerSnapshot].
         *
         * Order of checks is fixed so the refusal code is deterministic:
         * same uid -> ok; privileged/unknown uid -> CALLER_NOT_AUTHORIZED; no installed package ->
         * CALLER_NOT_AUTHORIZED; missing permission -> PERMISSION_DENIED; wrong signing certificate
         * -> CALLER_NOT_AUTHORIZED; otherwise ok.
         */
        fun decide(snapshot: SdkCallerSnapshot): SdkResultCode {
            if (snapshot.uid < 0) return SdkResultCode.CALLER_NOT_AUTHORIZED
            if (snapshot.uid == snapshot.ownUid) return SdkResultCode.OK
            if (snapshot.uid < FIRST_APPLICATION_UID) return SdkResultCode.CALLER_NOT_AUTHORIZED
            if (snapshot.packageNames.isEmpty()) return SdkResultCode.CALLER_NOT_AUTHORIZED
            if (!snapshot.permissionGranted) return SdkResultCode.PERMISSION_DENIED
            if (!snapshot.signatureMatches) return SdkResultCode.CALLER_NOT_AUTHORIZED
            return SdkResultCode.OK
        }
    }
}
