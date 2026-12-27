package com.hyperdm.app.features.vault

import android.view.View
import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.autofill.AutofillFieldDescriptor
import com.hyperdm.browser.autofill.AutofillFieldKind
import com.hyperdm.browser.autofill.AutofillFormDescriptor
import com.hyperdm.browser.autofill.AutofillOrigin
import org.junit.Test

private val HTTPS_ORIGIN = AutofillOrigin("https", "example.com", 443)
private val HTTP_ORIGIN = AutofillOrigin("http", "example.com", 80)

private fun form(
    formId: String,
    vararg fields: Pair<String, AutofillFieldKind>,
): AutofillFormDescriptor = AutofillFormDescriptor(
    formId = formId,
    fields = fields.map { (id, kind) -> AutofillFieldDescriptor(id, kind) },
)

private fun planFor(
    origin: AutofillOrigin = HTTPS_ORIGIN,
    vararg forms: AutofillFormDescriptor,
    fieldAttributes: Map<String, Map<String, String>> = emptyMap(),
    fieldTags: Map<String, String> = emptyMap(),
): AutofillViewStructurePlan = AutofillCompatHelper.buildPlan(
    origin = origin,
    forms = forms.toList(),
    fieldAttributes = fieldAttributes,
    fieldTags = fieldTags,
)

private class RecordingSession : AutofillStructureSession {
    val calls = ArrayList<String>()

    override fun openNode(node: AutofillVirtualNode, className: String) {
        calls += "open:${node.virtualId}:${node.role}:$className"
    }

    override fun applyHint(virtualId: Int, hint: AutofillHint) {
        calls += "hint:$virtualId:${hint.hintValue}"
    }

    override fun applyHtmlAttributes(virtualId: Int, attributes: Map<String, String>) {
        calls += "attrs:$virtualId:${attributes.toSortedMap()}"
    }
}

class AutofillCompatHelperTest {

    // --- Hint vocabulary contract ------------------------------------------------

    @Test
    fun `hint vocabulary maps every W13-07 field kind exactly once`() {
        val kinds = AutofillHint.entries.map { it.fieldKind }
        assertThat(kinds).containsExactlyElementsIn(AutofillFieldKind.entries)
        assertThat(kinds).hasSize(AutofillFieldKind.entries.size)
        for (kind in AutofillFieldKind.entries) {
            val hint = AutofillHint.forFieldKind(kind)
            assertThat(hint.fieldKind).isEqualTo(kind)
            assertThat(AutofillHint.fromHintValue(hint.hintValue)).isEqualTo(hint)
        }
    }

    @Test
    fun `hint vocabulary is closed and pinned to the expected tokens`() {
        assertThat(AutofillHint.entries.map { it.hintValue })
            .containsExactly("username", "password", "newPassword")
            .inOrder()
        for (hint in AutofillHint.entries) {
            // One single token: no whitespace, no commas, no page-derived text.
            assertThat(hint.hintValue).matches("[A-Za-z]+")
            assertThat(AutofillCompatHelper.androidAutofillHints(hint))
                .containsExactly(hint.hintValue)
        }
        assertThat(AutofillHint.fromHintValue("emailAddress")).isNull()
        assertThat(AutofillHint.fromHintValue("")).isNull()
        assertThat(AutofillHint.fromHintValue("USERNAME")).isNull()
    }

    @Test
    fun `hint tokens match the Android View autofill hint constants`() {
        assertThat(AutofillHint.USERNAME.hintValue).isEqualTo(View.AUTOFILL_HINT_USERNAME)
        assertThat(AutofillHint.PASSWORD.hintValue).isEqualTo(View.AUTOFILL_HINT_PASSWORD)
        // Android has no View constant for new-password; the literal is the Bitwarden token.
        assertThat(AutofillHint.NEW_PASSWORD.hintValue).isEqualTo("newPassword")
        assertThat(AutofillHint.entries.map { it.hintValue }.toSet())
            .doesNotContain(View.AUTOFILL_HINT_EMAIL_ADDRESS)
    }

    @Test
    fun `autofill type and sensitivity contract per hint`() {
        for (hint in AutofillHint.entries) {
            assertThat(hint.autofillType).isEqualTo(View.AUTOFILL_TYPE_TEXT)
            assertThat(hint.autofillType).isEqualTo(AutofillCompatHelper.AUTOFILL_TYPE_TEXT)
        }
        assertThat(AutofillHint.entries.filter { it.isSensitive })
            .containsExactly(AutofillHint.PASSWORD, AutofillHint.NEW_PASSWORD)
        assertThat(AutofillHint.entries.filter { it.supportsGenerator })
            .containsExactly(AutofillHint.NEW_PASSWORD)
    }

    @Test
    fun `importantForAutofill contract keeps third-party providers out of vault views`() {
        assertThat(AutofillCompatHelper.importantForAutofillFor(AutofillSurface.BROWSER_CONTENT))
            .isEqualTo(View.IMPORTANT_FOR_AUTOFILL_YES)
        assertThat(AutofillCompatHelper.importantForAutofillFor(AutofillSurface.VAULT_PRIVATE))
            .isEqualTo(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS)
        assertThat(AutofillCompatHelper.AUTOFILL_TYPE_NONE).isEqualTo(View.AUTOFILL_TYPE_NONE)
    }

    // --- View structure plan -----------------------------------------------------

    @Test
    fun `https login form yields document form field structure with hints`() {
        val plan = planFor(
            forms = arrayOf(
                form(
                    "form-1",
                    "f-user" to AutofillFieldKind.USERNAME,
                    "f-pass" to AutofillFieldKind.PASSWORD,
                ),
            ),
        )
        assertThat(plan.eligible).isTrue()
        assertThat(plan.origin).isEqualTo(HTTPS_ORIGIN)
        assertThat(plan.nodes.map { it.role }).containsExactly(
            AutofillVirtualRole.DOCUMENT,
            AutofillVirtualRole.FORM,
            AutofillVirtualRole.FIELD,
            AutofillVirtualRole.FIELD,
        ).inOrder()
        assertThat(plan.nodes.map { it.virtualId }).containsExactly(1, 2, 3, 4).inOrder()
        assertThat(plan.nodes.map { it.parentVirtualId }).containsExactly(null, 1, 2, 2).inOrder()
        assertThat(plan.nodes.map { it.depth }).containsExactly(0, 1, 2, 2).inOrder()
        assertThat(plan.root?.virtualId).isEqualTo(AutofillCompatHelper.ROOT_VIRTUAL_ID)
        assertThat(plan.nodes.map { it.hint }).containsExactly(
            null,
            null,
            AutofillHint.USERNAME,
            AutofillHint.PASSWORD,
        ).inOrder()
        assertThat(plan.hintedNodes.map { it.virtualId }).containsExactly(3, 4).inOrder()
        // Hints are carried on fields only.
        for (node in plan.nodes) {
            if (node.role != AutofillVirtualRole.FIELD) assertThat(node.hint).isNull()
        }
    }

    @Test
    fun `new-password field gets the Bitwarden signup hint`() {
        val plan = planFor(
            forms = arrayOf(
                form(
                    "signup",
                    "f-user" to AutofillFieldKind.USERNAME,
                    "f-new" to AutofillFieldKind.NEW_PASSWORD,
                ),
            ),
        )
        val field = plan.nodes.single { it.virtualId == 4 }
        assertThat(field.role).isEqualTo(AutofillVirtualRole.FIELD)
        assertThat(field.hint).isEqualTo(AutofillHint.NEW_PASSWORD)
        assertThat(field.hint?.hintValue).isEqualTo("newPassword")
        assertThat(field.hint?.isSensitive).isTrue()
        assertThat(field.hint?.supportsGenerator).isTrue()
    }

    @Test
    fun `insecure origin produces no structure and no provider calls`() {
        val plan = planFor(
            origin = HTTP_ORIGIN,
            forms = arrayOf(
                form("form-1", "f-user" to AutofillFieldKind.USERNAME, "f-pass" to AutofillFieldKind.PASSWORD),
            ),
        )
        assertThat(plan.eligible).isFalse()
        assertThat(plan.origin).isEqualTo(HTTP_ORIGIN)
        assertThat(plan.nodes).isEmpty()
        assertThat(plan.root).isNull()
        assertThat(plan.hintedNodes).isEmpty()

        val session = RecordingSession()
        AutofillCompatHelper.applyPlan(plan, session)
        assertThat(session.calls).isEmpty()
    }

    @Test
    fun `https page without detected forms still yields only the document root`() {
        val plan = planFor()
        assertThat(plan.eligible).isTrue()
        assertThat(plan.nodes).hasSize(1)
        val root = plan.nodes.single()
        assertThat(root.role).isEqualTo(AutofillVirtualRole.DOCUMENT)
        assertThat(root.virtualId).isEqualTo(AutofillCompatHelper.ROOT_VIRTUAL_ID)
        assertThat(root.parentVirtualId).isNull()
        assertThat(root.depth).isEqualTo(0)
        assertThat(root.hint).isNull()
    }

    @Test
    fun `multiple forms are grouped and virtual ids stay well formed`() {
        val plan = planFor(
            forms = arrayOf(
                form("form-1", "a" to AutofillFieldKind.USERNAME),
                form("form-2", "b" to AutofillFieldKind.PASSWORD, "c" to AutofillFieldKind.NEW_PASSWORD),
            ),
        )
        assertThat(plan.nodes.map { it.role }).containsExactly(
            AutofillVirtualRole.DOCUMENT,
            AutofillVirtualRole.FORM,
            AutofillVirtualRole.FIELD,
            AutofillVirtualRole.FORM,
            AutofillVirtualRole.FIELD,
            AutofillVirtualRole.FIELD,
        ).inOrder()
        assertThat(plan.nodes.map { it.virtualId }).containsExactly(1, 2, 3, 4, 5, 6).inOrder()
        assertThat(plan.nodes.map { it.parentVirtualId }).containsExactly(null, 1, 2, 1, 4, 4).inOrder()
        assertThat(plan.hintedNodes.map { it.hint }).containsExactly(
            AutofillHint.USERNAME,
            AutofillHint.PASSWORD,
            AutofillHint.NEW_PASSWORD,
        ).inOrder()

        val ids = plan.nodes.map { it.virtualId }
        assertThat(ids).isInOrder()
        assertThat(ids.toSet()).hasSize(ids.size)
        assertThat(ids.first()).isEqualTo(AutofillCompatHelper.ROOT_VIRTUAL_ID)
        for (node in plan.nodes) {
            assertThat(node.depth).isAtMost(AutofillCompatHelper.MAX_VIRTUAL_DEPTH)
            val parentId = node.parentVirtualId
            if (parentId == null) {
                assertThat(node.role).isEqualTo(AutofillVirtualRole.DOCUMENT)
            } else {
                val parent = plan.nodes.single { it.virtualId == parentId }
                assertThat(node.depth).isEqualTo(parent.depth + 1)
                assertThat(parent.role).isNotEqualTo(AutofillVirtualRole.FIELD)
            }
        }
    }

    @Test
    fun `plan is deterministic across identical inputs`() {
        val forms = arrayOf(
            form("form-1", "f-user" to AutofillFieldKind.USERNAME, "f-pass" to AutofillFieldKind.PASSWORD),
        )
        val attrs = mapOf("f-pass" to mapOf("type" to "password", "autocomplete" to "current-password"))
        val first = planFor(forms = forms, fieldAttributes = attrs)
        val second = planFor(forms = forms, fieldAttributes = attrs)
        assertThat(first).isEqualTo(second)
        assertThat(first.toString()).isEqualTo(second.toString())
    }

    @Test
    fun `platform class names mirror GeckoView virtual nodes`() {
        assertThat(AutofillCompatHelper.classNameFor(AutofillVirtualRole.DOCUMENT))
            .isEqualTo("android.view.View")
        assertThat(AutofillCompatHelper.classNameFor(AutofillVirtualRole.FORM))
            .isEqualTo("android.view.ViewGroup")
        assertThat(AutofillCompatHelper.classNameFor(AutofillVirtualRole.FIELD))
            .isEqualTo("android.widget.EditText")
    }

    @Test
    fun `field tags are normalised to editable tags only`() {
        val plan = planFor(
            forms = arrayOf(
                form(
                    "form-1",
                    "f-upper" to AutofillFieldKind.USERNAME,
                    "f-textarea" to AutofillFieldKind.PASSWORD,
                    "f-div" to AutofillFieldKind.NEW_PASSWORD,
                    "f-missing" to AutofillFieldKind.USERNAME,
                ),
            ),
            fieldTags = mapOf(
                "f-upper" to "INPUT",
                "f-textarea" to " textarea ",
                "f-div" to "div",
            ),
        )
        val fields = plan.nodes.filter { it.role == AutofillVirtualRole.FIELD }
        assertThat(fields.map { it.htmlTag })
            .containsExactly("input", "textarea", "input", "input")
            .inOrder()
    }

    // --- Hint attribute classification -------------------------------------------

    @Test
    fun `autocomplete token wins over type and maps to the closed vocabulary`() {
        val cases = listOf(
            mapOf("autocomplete" to "current-password") to AutofillHint.PASSWORD,
            mapOf("autocomplete" to "new-password") to AutofillHint.NEW_PASSWORD,
            mapOf("autocomplete" to "username") to AutofillHint.USERNAME,
            mapOf("autocomplete" to "email") to AutofillHint.USERNAME,
            mapOf("autocomplete" to "section-blue shipping new-password") to AutofillHint.NEW_PASSWORD,
            mapOf("autocomplete" to "CURRENT-PASSWORD", "type" to "password") to AutofillHint.PASSWORD,
            mapOf("autocomplete" to "new-password", "type" to "password") to AutofillHint.NEW_PASSWORD,
        )
        for ((attributes, expected) in cases) {
            assertThat(AutofillCompatHelper.classifyHtmlHints(attributes))
                .isEqualTo(expected)
        }
    }

    @Test
    fun `author opt-out and non-credential fields yield no hint`() {
        val cases = listOf(
            mapOf("autocomplete" to "off", "type" to "password"),
            mapOf("autocomplete" to "one-time-code"),
            mapOf("autocomplete" to "cc-number"),
            mapOf("autocomplete" to "given-name"),
            mapOf("autocomplete" to "search"),
            mapOf("type" to "text"),
            mapOf("type" to "checkbox"),
            mapOf("type" to "url"),
            emptyMap(),
        )
        for (attributes in cases) {
            assertThat(AutofillCompatHelper.classifyHtmlHints(attributes)).isNull()
        }
    }

    @Test
    fun `type fallback classifies password and email only`() {
        assertThat(AutofillCompatHelper.classifyHtmlHints(mapOf("type" to "password")))
            .isEqualTo(AutofillHint.PASSWORD)
        assertThat(AutofillCompatHelper.classifyHtmlHints(mapOf("type" to "PASSWORD")))
            .isEqualTo(AutofillHint.PASSWORD)
        assertThat(AutofillCompatHelper.classifyHtmlHints(mapOf("type" to "email")))
            .isEqualTo(AutofillHint.USERNAME)
    }

    @Test
    fun `geckoView node classification only accepts editable tags`() {
        assertThat(AutofillCompatHelper.hintForGeckoViewNode("input", mapOf("type" to "password")))
            .isEqualTo(AutofillHint.PASSWORD)
        assertThat(AutofillCompatHelper.hintForGeckoViewNode("TEXTAREA", mapOf("autocomplete" to "username")))
            .isEqualTo(AutofillHint.USERNAME)
        assertThat(AutofillCompatHelper.hintForGeckoViewNode("div", mapOf("type" to "password")))
            .isNull()
        assertThat(AutofillCompatHelper.hintForGeckoViewNode("form", mapOf("autocomplete" to "username")))
            .isNull()
        assertThat(AutofillCompatHelper.hintForGeckoViewNode("", mapOf("type" to "password")))
            .isNull()
    }

    // --- Attribute allowlist / secret hygiene -------------------------------------

    @Test
    fun `attribute sanitizer keeps only hint tokens and drops page content`() {
        val sanitized = AutofillCompatHelper.sanitizeHtmlAttributes(
            mapOf(
                "value" to "hunter2",
                "name" to "passwd",
                "id" to "login-password",
                "placeholder" to "Enter your password",
                "aria-label" to "Password",
                "data-testid" to "pw",
                "Type" to "PASSWORD",
                "autocomplete" to "section-login current-password",
            ),
        )
        assertThat(sanitized).containsExactly(
            "autocomplete", "section-login current-password",
            "type", "password",
        )
        assertThat(sanitized).doesNotContainKey("value")
        assertThat(sanitized).doesNotContainKey("name")
        assertThat(sanitized).doesNotContainKey("id")
        assertThat(sanitized).doesNotContainKey("placeholder")
        assertThat(sanitized.keys).containsExactly("autocomplete", "type").inOrder()
    }

    @Test
    fun `attribute sanitizer rejects malformed and oversized tokens`() {
        assertThat(
            AutofillCompatHelper.sanitizeHtmlAttributes(mapOf("type" to "password; name=hunter2")),
        ).isEmpty()
        assertThat(
            AutofillCompatHelper.sanitizeHtmlAttributes(mapOf("type" to "a".repeat(65))),
        ).isEmpty()
        assertThat(
            AutofillCompatHelper.sanitizeHtmlAttributes(mapOf("type" to "   ")),
        ).isEmpty()
        assertThat(
            AutofillCompatHelper.sanitizeHtmlAttributes(mapOf("autocomplete" to "a".repeat(64))),
        ).containsExactly("autocomplete", "a".repeat(64))
    }

    @Test
    fun `plan never carries field values or page attributes`() {
        val plan = planFor(
            forms = arrayOf(form("form-1", "f-pass" to AutofillFieldKind.PASSWORD)),
            fieldAttributes = mapOf(
                "f-pass" to mapOf(
                    "type" to "password",
                    "autocomplete" to "current-password",
                    "value" to "hunter2",
                    "name" to "password",
                ),
            ),
        )
        val field = plan.nodes.single { it.role == AutofillVirtualRole.FIELD }
        assertThat(field.htmlAttributes).containsExactly(
            "autocomplete", "current-password",
            "type", "password",
        )
        assertThat(plan.toString()).doesNotContain("hunter2")
        assertThat(field.toString()).doesNotContain("hunter2")
        assertThat(field.toString()).doesNotContain("current-password")
        assertThat(plan.toString()).isEqualTo(
            "AutofillViewStructurePlan(origin=https://example.com, eligible=true, nodes=3, hinted=1)",
        )
    }

    // --- Port application order ---------------------------------------------------

    @Test
    fun `applyPlan opens all nodes then applies hints then attributes`() {
        val plan = planFor(
            forms = arrayOf(
                form(
                    "form-1",
                    "f-user" to AutofillFieldKind.USERNAME,
                    "f-pass" to AutofillFieldKind.PASSWORD,
                ),
            ),
            fieldAttributes = mapOf(
                "f-pass" to mapOf("type" to "password", "autocomplete" to "current-password"),
            ),
        )
        val session = RecordingSession()
        AutofillCompatHelper.applyPlan(plan, session)
        assertThat(session.calls).containsExactly(
            "open:1:DOCUMENT:android.view.View",
            "open:2:FORM:android.view.ViewGroup",
            "open:3:FIELD:android.widget.EditText",
            "open:4:FIELD:android.widget.EditText",
            "hint:3:username",
            "hint:4:password",
            "attrs:4:{autocomplete=current-password, type=password}",
        ).inOrder()
    }

    @Test
    fun `applyPlan on a new-password plan emits the newPassword hint token`() {
        val plan = planFor(
            forms = arrayOf(form("signup", "f-new" to AutofillFieldKind.NEW_PASSWORD)),
        )
        val session = RecordingSession()
        AutofillCompatHelper.applyPlan(plan, session)
        assertThat(session.calls).containsExactly(
            "open:1:DOCUMENT:android.view.View",
            "open:2:FORM:android.view.ViewGroup",
            "open:3:FIELD:android.widget.EditText",
            "hint:3:newPassword",
        ).inOrder()
    }

    @Test
    fun `applyPlan on an empty https page opens only the document root`() {
        val plan = planFor()
        val session = RecordingSession()
        AutofillCompatHelper.applyPlan(plan, session)
        assertThat(session.calls).containsExactly("open:1:DOCUMENT:android.view.View")
    }

    // --- GeckoView hint gap and fallback (W13-12) ---------------------------------

    @Test
    fun `geckoview hint tokens never resolve to newPassword`() {
        // GeckoView exposes only emailAddress, password, url and username; none of them,
        // nor any other token, can produce NEW_PASSWORD.
        assertThat(AutofillHint.fromGeckoViewHintToken("username")).isEqualTo(AutofillHint.USERNAME)
        assertThat(AutofillHint.fromGeckoViewHintToken("emailAddress")).isEqualTo(AutofillHint.USERNAME)
        assertThat(AutofillHint.fromGeckoViewHintToken("password")).isEqualTo(AutofillHint.PASSWORD)
        assertThat(AutofillHint.fromGeckoViewHintToken("url")).isNull()
        assertThat(AutofillHint.fromGeckoViewHintToken("newPassword")).isNull()
        assertThat(AutofillHint.fromGeckoViewHintToken("new-password")).isNull()
        assertThat(AutofillHint.fromGeckoViewHintToken("")).isNull()
        for (token in listOf("username", "emailAddress", "password", "url", "newPassword")) {
            assertThat(AutofillHint.fromGeckoViewHintToken(token))
                .isNotEqualTo(AutofillHint.NEW_PASSWORD)
        }
    }

    @Test
    fun `resolveHintForNode prefers the W13-07 detection including newPassword`() {
        // The W13-07 kind is the only source of NEW_PASSWORD for the Android structure.
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = AutofillFieldKind.NEW_PASSWORD,
                tag = "input",
                attributes = mapOf("type" to "password"),
            ),
        ).isEqualTo(AutofillHint.NEW_PASSWORD)
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = AutofillFieldKind.NEW_PASSWORD,
                tag = "div",
                attributes = emptyMap(),
            ),
        ).isEqualTo(AutofillHint.NEW_PASSWORD)
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = AutofillFieldKind.PASSWORD,
                tag = "input",
                attributes = mapOf("autocomplete" to "new-password"),
            ),
        ).isEqualTo(AutofillHint.PASSWORD)
    }

    @Test
    fun `resolveHintForNode falls back to autocomplete then GeckoView then type`() {
        // Author autocomplete wins over GeckoView tokens.
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = null,
                tag = "input",
                attributes = mapOf("type" to "password", "autocomplete" to "new-password"),
                geckoViewHintTokens = listOf("password"),
            ),
        ).isEqualTo(AutofillHint.NEW_PASSWORD)
        // An explicit opt-out never falls through to GeckoView or type.
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = null,
                tag = "input",
                attributes = mapOf("type" to "password", "autocomplete" to "off"),
                geckoViewHintTokens = listOf("password"),
            ),
        ).isNull()
        // GeckoView tokens fill the gap when no autocomplete attribute exists.
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = null,
                tag = "input",
                attributes = mapOf("type" to "text"),
                geckoViewHintTokens = listOf("emailAddress"),
            ),
        ).isEqualTo(AutofillHint.USERNAME)
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = null,
                tag = "input",
                attributes = emptyMap(),
                geckoViewHintTokens = listOf("url", "password"),
            ),
        ).isEqualTo(AutofillHint.PASSWORD)
        // Type-only fallback still works without any GeckoView token.
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = null,
                tag = "input",
                attributes = mapOf("type" to "password"),
            ),
        ).isEqualTo(AutofillHint.PASSWORD)
        // Non-editable tags yield no hint without a W13-07 detection.
        assertThat(
            AutofillCompatHelper.resolveHintForNode(
                detectedKind = null,
                tag = "div",
                attributes = mapOf("type" to "password", "autocomplete" to "new-password"),
                geckoViewHintTokens = listOf("password"),
            ),
        ).isNull()
    }
}
