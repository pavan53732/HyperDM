package com.hyperdm.app.sdk

import com.hyperdm.core.sdk.SdkResultCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the SDK caller gate (`1DM_COMPLETE_FEATURE_CAPTURE` 2.23.11, H7).
 *
 * The manifest-level `protectionLevel="signature"` bind permission is enforced by ActivityManager
 * before `onBind`; these tests cover the runtime layer that re-checks the caller uid, the granted
 * permission and the signing certificate on every request and progress dispatch.
 */
class SdkPermissionGateTest {

    @Test
    fun `permission name is the signature-level bind permission`() {
        assertEquals("com.hyperdm.app.permission.BIND_HYPERDM_SDK", SdkPermissionGate.PERMISSION_NAME)
    }

    @Test
    fun `own process uid is authorized without a permission round trip`() {
        val snapshot = snapshot(uid = OWN_UID, packages = listOf(OWN_PACKAGE), ownUid = OWN_UID)
        assertEquals(SdkResultCode.OK, SdkPermissionGate.decide(snapshot))
    }

    @Test
    fun `partner caller with permission and matching signature is authorized`() {
        assertTrue(SdkPermissionGate.decide(partnerSnapshot()).isSuccess)
        assertEquals(SdkResultCode.OK, SdkPermissionGate.decide(partnerSnapshot()))
    }

    @Test
    fun `caller without the bind permission is refused with PERMISSION_DENIED`() {
        val snapshot = snapshot(
            uid = STRANGER_UID,
            packages = listOf(STRANGER_PACKAGE),
            permissionGranted = false,
            signatureMatches = true,
        )
        assertEquals(SdkResultCode.PERMISSION_DENIED, SdkPermissionGate.decide(snapshot))
    }

    @Test
    fun `caller with the permission but a foreign signature is refused with CALLER_NOT_AUTHORIZED`() {
        val snapshot = snapshot(
            uid = STRANGER_UID,
            packages = listOf(STRANGER_PACKAGE),
            permissionGranted = true,
            signatureMatches = false,
        )
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, SdkPermissionGate.decide(snapshot))
        assertFalse(SdkPermissionGate.decide(snapshot).isSuccess)
    }

    @Test
    fun `uid that owns no installed package is refused with CALLER_NOT_AUTHORIZED`() {
        val snapshot = snapshot(uid = STRANGER_UID, packages = emptyList(), permissionGranted = true)
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, SdkPermissionGate.decide(snapshot))
    }

    @Test
    fun `privileged and unknown uids are refused even when they claim the permission`() {
        val system = snapshot(uid = SdkPermissionGate.SYSTEM_UID, packages = listOf("android"), signatureMatches = true)
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, SdkPermissionGate.decide(system))

        val root = snapshot(uid = 0, packages = listOf("root"), signatureMatches = true)
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, SdkPermissionGate.decide(root))

        val negative = snapshot(uid = -1, packages = listOf(PARTNER_PACKAGE))
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, SdkPermissionGate.decide(negative))
    }

    @Test
    fun `authorizeUid returns the typed decision for the requested uid`() {
        val inspector = ScriptedSdkCallerInspector(
            byUid = { uid ->
                if (uid == PARTNER_UID) {
                    partnerSnapshot(uid)
                } else {
                    SdkCallerSnapshot(
                        uid = uid,
                        ownUid = OWN_UID,
                        ownPackage = OWN_PACKAGE,
                        packageNames = listOf(STRANGER_PACKAGE),
                        permissionGranted = false,
                        signatureMatches = false,
                    )
                }
            },
        )
        val gate = SdkPermissionGate(inspector)

        val allowed = gate.authorizeUid(PARTNER_UID)
        assertTrue(allowed.isAuthorized)
        assertEquals(SdkResultCode.OK, allowed.code)
        assertEquals(PARTNER_UID, allowed.uid)

        val refused = gate.authorizeUid(STRANGER_UID)
        assertFalse(refused.isAuthorized)
        assertEquals(SdkResultCode.PERMISSION_DENIED, refused.code)
        assertEquals(STRANGER_UID, refused.uid)
        assertTrue(inspector.requestedUids.containsAll(listOf(PARTNER_UID, STRANGER_UID)))
    }

    @Test
    fun `negative uid and inspector failures fail closed`() {
        val gate = SdkPermissionGate(authorizedInspector())
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, gate.authorizeUid(-5).code)

        val failing = SdkPermissionGate(
            object : SdkCallerInspector {
                override fun currentCaller(): SdkCallerSnapshot = error("binder identity unavailable")

                override fun callerForUid(uid: Int): SdkCallerSnapshot = error("pm unavailable")
            },
        )
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, failing.authorizeUid(PARTNER_UID).code)
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, failing.authorizeCaller().code)
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, failing.authorizeBindEntry().code)
        assertEquals(null, failing.currentCallerSnapshot())
    }

    @Test
    fun `authorizeCaller evaluates the current binder caller`() {
        val inspector = ScriptedSdkCallerInspector(current = partnerSnapshot())
        val gate = SdkPermissionGate(inspector)
        assertEquals(SdkResultCode.OK, gate.authorizeCaller().code)

        inspector.current = strangerSnapshot()
        assertEquals(SdkResultCode.PERMISSION_DENIED, gate.authorizeCaller().code)
    }

    @Test
    fun `bind entry accepts the platform proxy and authorized callers only`() {
        val inspector = ScriptedSdkCallerInspector(
            current = SdkCallerSnapshot(
                uid = SdkPermissionGate.SYSTEM_UID,
                ownUid = OWN_UID,
                ownPackage = OWN_PACKAGE,
                packageNames = listOf("android"),
                permissionGranted = false,
                signatureMatches = false,
            ),
        )
        val gate = SdkPermissionGate(inspector)
        // ActivityManager has already enforced the manifest signature permission for this path.
        assertTrue(gate.authorizeBindEntry().isAuthorized)

        inspector.current = partnerSnapshot()
        assertTrue(gate.authorizeBindEntry().isAuthorized)

        inspector.current = strangerSnapshot()
        val refused = gate.authorizeBindEntry()
        assertFalse(refused.isAuthorized)
        assertEquals(SdkResultCode.PERMISSION_DENIED, refused.code)

        inspector.current = partnerSnapshot().copy(signatureMatches = false)
        assertEquals(SdkResultCode.CALLER_NOT_AUTHORIZED, gate.authorizeBindEntry().code)
    }
}
