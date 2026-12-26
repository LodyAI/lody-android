package app.lody.android.e2ee

import app.lody.android.auth.Workspace
import app.lody.android.e2ee.gate.E2eeRedaction
import app.lody.android.e2ee.join.E2eeInviteLinks
import app.lody.android.e2ee.join.InviteWebHandoff
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.pairing.CrockfordBase32
import app.lody.android.e2ee.pairing.E2eePairingLinks
import app.lody.android.e2ee.pairing.QrCodeMatrix
import app.lody.android.e2ee.pairing.QrScanPurpose
import app.lody.android.e2ee.settings.SafetyNumberComparison
import app.lody.android.e2ee.settings.SafetyNumberFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class E2eeDeepLinkAndRedactionTest {
    private val sampleCode = "0123456789ABCDEFGHJKMNPQRSTV" // 28 valid Crockford chars

    @Test
    fun crockfordNormalizesAmbiguousCharsAndValidatesLength() {
        assertEquals(28, sampleCode.length)
        assertTrue(CrockfordBase32.isValidPairingCode(sampleCode))

        val groupedLower = "o123-4567-89ab-cdef-ghjk-mnpq-rstv"
        val normalized = CrockfordBase32.normalize(groupedLower)
        assertEquals(sampleCode, normalized)
        assertTrue(CrockfordBase32.isValidPairingCode(groupedLower))
        assertEquals("0123-4567-89AB-CDEF-GHJK-MNPQ-RSTV", CrockfordBase32.formatGrouped(groupedLower))

        val withLAndI = "il00-0000-0000-0000-0000-0000-0000"
        assertEquals("1100000000000000000000000000", CrockfordBase32.normalize(withLAndI))
        assertTrue(CrockfordBase32.isValidPairingCode(withLAndI))

        assertFalse(CrockfordBase32.isValidPairingCode("0123")) // too short
        assertFalse(CrockfordBase32.isValidPairingCode(sampleCode + "0")) // too long
        assertFalse(CrockfordBase32.isValidPairingCode("U" + sampleCode.drop(1))) // 'U' excluded in Crockford
    }

    @Test
    fun pairingDeepLinksParseValidateAndRedactSecrets() {
        val grouped = CrockfordBase32.formatGrouped(sampleCode)
        val uri1 = "lody://pair/$grouped?lookup=lk_123"
        val parsed1 = E2eePairingLinks.parseDeepLink(uri1)
        assertNotNull(parsed1)
        assertEquals(sampleCode, parsed1!!.code)
        assertEquals("lk_123", parsed1.lookupId)
        assertFalse(parsed1.toString().contains(sampleCode))

        val parsed2 = E2eePairingLinks.parseDeepLink("lody://pair?code=$sampleCode")
        assertNotNull(parsed2)
        assertEquals(sampleCode, parsed2!!.code)

        val parsed3 = E2eePairingLinks.parseDeepLink("https://lody.ai/pair/$sampleCode")
        assertNotNull(parsed3)
        assertEquals(sampleCode, parsed3!!.code)

        val roundTrip = E2eePairingLinks.parseDeepLink(E2eePairingLinks.buildPairingUri(sampleCode))
        assertEquals(sampleCode, roundTrip?.code)

        for (bad in listOf(
            "lody://pair/SHORT",
            "lody://pair/${sampleCode}EXTRA",
            "http://lody.ai/pair/$sampleCode",
            "https://evil.example/pair/$sampleCode",
            "https://user:pass@lody.ai/pair/$sampleCode",
            "https://lody.ai:443/pair/$sampleCode",
            "lody://pair/..\n$sampleCode",
        )) {
            assertNull("Expected rejection for $bad", E2eePairingLinks.parseDeepLink(bad))
        }

        val redacted = E2eePairingLinks.redactForLog(uri1)
        assertFalse(redacted.contains(sampleCode))
        assertFalse(redacted.contains(grouped))
    }

    @Test
    fun inviteLinksParseHashSecretAppLinksAndRedactInToStringAndLogs() {
        val secret = "inviteCipherSecret_9876543210"
        val url1 = "lody://invite/inv_42?workspace=ws_9&workspaceName=Alpha&inviter=Alice#s=$secret"
        val p1 = E2eeInviteLinks.parse(url1)
        assertNotNull(p1)
        assertEquals("ws_9", p1!!.workspaceId)
        assertEquals("inv_42", p1.inviteId)
        assertEquals(secret, p1.secret)
        assertNull(p1.workspaceNameHint)
        assertNull(p1.inviterHint)
        assertFalse(p1.toString().contains(secret))

        val pending = p1.toPendingInvite()
        assertFalse(pending.toString().contains(secret))

        val appLink = "https://lody.ai/acme-org/invite/inv_77#s=$secret&o=%7B%22k%22%3A1%7D"
        val p2 = E2eeInviteLinks.parse(appLink)
        assertNotNull(p2)
        assertEquals("acme-org", p2!!.workspaceSlug)
        assertEquals("inv_77", p2.inviteId)
        assertEquals(secret, p2.secret)
        assertEquals("""{"k":1}""", p2.offerJson)
        assertFalse(p2.toString().contains(secret))
        assertFalse(p2.toString().contains("""{"k":1}"""))
        // A slug is untrusted link text: never substituted as the workspace id.
        assertNull(p2.workspaceId)
        assertNull(p2.toPendingInvite().workspaceId)
        assertNull(p2.resolveWorkspaceId(listOf(Workspace(id = "ws-other", name = "Other", slug = "other-org"))))
        // Only a known workspace with that exact slug resolves it to its id.
        val known = listOf(Workspace(id = "ws-acme-id", name = "Acme", slug = "acme-org"))
        assertEquals("ws-acme-id", p2.resolveWorkspaceId(known))
        assertEquals("ws-acme-id", p2.toPendingInvite(known).workspaceId)
        // An explicit workspace id always wins over the slug lookup.
        assertEquals("ws_9", p1.resolveWorkspaceId(known))

        val joinLink = "https://lody.ai/join/inv_88#s=$secret"
        val p3 = E2eeInviteLinks.parse(joinLink)
        assertNotNull(p3)
        assertEquals("inv_88", p3!!.inviteId)

        for (bad in listOf(
            "lody://invite/inv_1", // missing #s=
            "lody://invite/inv_1#s=", // blank secret
            "https://evil.example/invite/inv_1#s=$secret",
            "http://lody.ai/invite/inv_1#s=$secret",
            "https://lody.ai:8443/invite/inv_1#s=$secret",
            "https://user:pass@lody.ai/invite/inv_1#s=$secret",
            "lody://invite/..#s=$secret",
        )) {
            assertNull("Expected rejection for $bad", E2eeInviteLinks.parse(bad))
        }

        // Plain `#s=` links carry no member offer and need no web handoff.
        assertNull(p3.memberOffer)
        assertFalse(p3.toPendingInvite().requiresWebJoin)

        val sanitized = E2eeInviteLinks.redactForLog(url1)
        assertFalse(sanitized.contains(secret))
        assertTrue(sanitized.contains("<redacted>"))
    }

    @Test
    fun redactionStripsSensitiveCodesFragmentsAndSafetyNumbers() {
        val raw = "Error opening lody://pair/$sampleCode and https://lody.ai/invite/i1#s=top_secret_val safety 12345 67890"
        val sanitized = E2eeRedaction.sanitize(raw).orEmpty()
        assertFalse(sanitized.contains(sampleCode))
        assertFalse(sanitized.contains("top_secret_val"))
        assertFalse(sanitized.contains("12345 67890"))
    }

    @Test
    fun qrCodeMatrixEncodesAndDecodesPairingUriRoundTrip() {
        val uri = E2eePairingLinks.buildPairingUri(sampleCode)
        val decoded = qrRoundTrip(uri)
        assertEquals(uri, decoded)
        assertEquals(sampleCode, QrScanPurpose.Pairing.codeFrom(decoded))
    }

    @Test
    fun safetyNumberQrRoundTripPreservesLedgerForVerification() {
        val ledger = "lody-ledger:1:42:${"af".repeat(32)}:${"fe".repeat(32)}"
        val scanned = requireNotNull(QrScanPurpose.SafetyNumber.codeFrom(qrRoundTrip(ledger)))
        val match = SafetyNumberFormatter.compare(ledger, scanned) as SafetyNumberComparison.Match
        assertTrue(match.scannedCode == ledger)
    }

    private fun qrRoundTrip(uri: String): String? {
        val matrix = QrCodeMatrix.encode(uri, margin = 4)
        assertNotNull(matrix)
        val side = matrix!!.size
        val scale = 4
        val width = side * scale
        val height = side * scale
        val luminance = ByteArray(width * height) { 0xFF.toByte() }
        for (y in 0 until side) {
            for (x in 0 until side) {
                val pixel = if (matrix[x, y]) 0x00.toByte() else 0xFF.toByte()
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        luminance[(y * scale + dy) * width + (x * scale + dx)] = pixel
                    }
                }
            }
        }
        return QrCodeMatrix.decodeFromLuminance(luminance, width, height)
    }

    @Test
    fun canonicalE2eeJoinLinkRoundTripsAndIsDeclaredInManifest() {
        val link = E2eeInviteLinks.buildBundleJoinLink(
            workspaceId = "ws-enc-42",
            genesisHash = "ab".repeat(32),
            inviteId = "tok-abc-123",
            offerCborB64 = "cbor-offer-payload",
            signatureB64 = "sig-payload",
        )
        assertTrue(link.startsWith("lody://e2ee/join#s="))

        val parsed = E2eeInviteLinks.parse(link)
        assertNotNull(parsed)
        assertEquals("ws-enc-42", parsed!!.workspaceId)
        assertEquals("tok-abc-123", parsed.inviteId)
        assertNotNull(parsed.offerJson)
        assertTrue(parsed.offerJson!!.contains("cbor-offer-payload"))
        assertTrue(parsed.offerJson!!.contains("sig-payload"))
        assertFalse(parsed.toString().contains("cbor-offer-payload"))
        assertFalse(parsed.toString().contains(parsed.secret))

        val pending = parsed.toPendingInvite()
        assertEquals("ws-enc-42", pending.workspaceId)
        assertEquals("tok-abc-123", pending.inviteId)
        assertEquals(parsed.offerJson, pending.offerJson)
        assertEquals(parsed.secret, pending.secret)

        // Invalid e2ee/join links without inviteId or valid bundle must fail closed.
        assertNull(E2eeInviteLinks.parse("lody://e2ee/join#s=not_a_json_bundle"))
        assertNull(E2eeInviteLinks.parse("lody://e2ee/unknown#s=${parsed.secret}"))

        val manifest = listOf(File("app/src/main/AndroidManifest.xml"), File("src/main/AndroidManifest.xml"))
            .first { it.isFile }
            .readText()
        assertTrue(
            "AndroidManifest.xml must accept lody://e2ee deep links",
            manifest.contains("""android:host="e2ee""""),
        )
    }

    @Test
    fun webMemberOfferInviteLinksKeepTheFullHttpsUrlForWebHandoff() {
        // Web generates `/join/<token>#e2ee=<offer>&s=<secret>` (e2ee-member-offer.ts).
        val secret = "memberSecret_0123456789"
        val offer = "AaBbCc-_memberOffer42"
        val web = "https://lody.ai/join/tok_55#e2ee=$offer&s=$secret"
        val parsed = E2eeInviteLinks.parse(web)!!
        assertEquals("tok_55", parsed.inviteId)
        assertEquals(offer, parsed.memberOffer)
        assertEquals(secret, parsed.secret)
        // The opaque member offer is not JSON and must not be fed to the JSON offer path.
        assertNull(parsed.offerJson)
        // The handoff URL is the original link, fragment included, so web can finish the join.
        assertEquals(web, parsed.webUrl)

        val pending = parsed.toPendingInvite()
        assertTrue(pending.requiresWebJoin)
        assertEquals(web, pending.webUrl)
        assertEquals(offer, pending.memberOffer)
        for (text in listOf(parsed.toString(), pending.toString())) {
            assertFalse(text, text.contains(secret))
            assertFalse(text, text.contains(offer))
            assertFalse(text, text.contains("#e2ee"))
        }

        // Slugged web links and param order are accepted too.
        val slugged = E2eeInviteLinks.parse("https://lody.ai/acme/join/tok_56#s=$secret&e2ee=$offer")!!
        assertEquals(offer, slugged.memberOffer)
        assertEquals("https://lody.ai/acme/join/tok_56#s=$secret&e2ee=$offer", slugged.webUrl)

        // A custom-scheme member offer maps to the canonical HTTPS join URL, never back to lody://.
        val custom = E2eeInviteLinks.parse("lody://join/tok_57#e2ee=$offer&s=$secret")!!
        assertEquals("https://lody.ai/join/tok_57#e2ee=$offer&s=$secret", custom.webUrl)
        assertTrue(custom.toPendingInvite().requiresWebJoin)

        // Logs redact web's member offer as well as the secret.
        assertFalse(E2eeInviteLinks.redactForLog(web).contains(offer))

        // A member offer without the secret is still rejected (fails closed).
        assertNull(E2eeInviteLinks.parse("https://lody.ai/join/tok_58#e2ee=$offer"))
    }

    @Test
    fun pendingInviteSurvivesSignInTeardownButNotLeavingAnAccount() {
        val store = E2eeSessionStore(WorkspaceModePins())
        store.receivePendingInvite(E2eeInviteLinks.parse("https://lody.ai/join/tok_60#e2ee=offer&s=sec")!!.toPendingInvite())
        // Signed out -> signed in: the invite the user opened while signed out stays.
        store.clearAll(preservePendingInvite = true)
        assertEquals("tok_60", store.pendingInvite.value?.inviteId)
        assertEquals("https://lody.ai/join/tok_60#e2ee=offer&s=sec", store.pendingInvite.value?.webUrl)
        // Sign-out or account switch away drops it.
        store.clearAll()
        assertNull(store.pendingInvite.value)
    }

    @Test
    fun webHandoffNeverResolvesBackToLody() {
        val self = "app.lody.android"
        assertEquals(
            "com.android.chrome",
            InviteWebHandoff.selectBrowser(self, defaultBrowser = "com.android.chrome", candidates = listOf(self, "org.mozilla.firefox", "com.android.chrome")),
        )
        // Lody itself (verified App Link) or the system resolver is never the target.
        assertEquals(
            "org.mozilla.firefox",
            InviteWebHandoff.selectBrowser(self, defaultBrowser = self, candidates = listOf(self, "org.mozilla.firefox")),
        )
        assertEquals(
            "org.mozilla.firefox",
            InviteWebHandoff.selectBrowser(self, defaultBrowser = "android", candidates = listOf("org.mozilla.firefox")),
        )
        assertNull(InviteWebHandoff.selectBrowser(self, defaultBrowser = self, candidates = listOf(self)))
    }
}
