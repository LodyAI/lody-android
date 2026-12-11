package app.lody.android.home

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncomingShareTest {
    @Test
    fun manifestRegistersHomeActivityForAllSystemShareTypes() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val pm = context.packageManager
        val cases = listOf(
            Intent(Intent.ACTION_SEND).setType("text/plain"),
            Intent(Intent.ACTION_SEND).setType("image/jpeg"),
            Intent(Intent.ACTION_SEND).setType("video/mp4"),
            Intent(Intent.ACTION_SEND).setType("application/pdf"),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*"),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*"),
        )
        for (shareIntent in cases) {
            val matches = pm.queryIntentActivities(shareIntent, PackageManager.MATCH_DEFAULT_ONLY)
            assertTrue(
                "Expected HomeActivity to match ${shareIntent.action} (${shareIntent.type})",
                matches.any { it.activityInfo?.name == HomeActivity::class.java.name },
            )
        }
    }

    @Test
    fun parsesSharedTextLinksAndDeduplicatesSubject() {
        val linkShare = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Lody Release Notes")
            putExtra(Intent.EXTRA_TEXT, "https://lody.ai/changelog")
        }
        val parsed = IncomingShares.parse(linkShare)
        assertNotNull(parsed)
        assertEquals("Lody Release Notes\nhttps://lody.ai/changelog", parsed!!.prompt)
        assertTrue(parsed.uris.isEmpty())
        assertEquals("text/plain", parsed.mimeType)
        assertFalse(parsed.droppedUnsafeUris)

        val duplicatedSubject = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Release Notes")
            putExtra(Intent.EXTRA_TEXT, "Release Notes — https://lody.ai/changelog")
        }
        assertEquals(
            "Release Notes — https://lody.ai/changelog",
            IncomingShares.parse(duplicatedSubject)!!.prompt,
        )

        val clipOnly = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            clipData = ClipData.newPlainText("note", "Check this snippet")
        }
        assertEquals("Check this snippet", IncomingShares.parse(clipOnly)!!.prompt)
    }

    @Test
    fun clampsOversizedSharedTextToComposerBudget() {
        val huge = "a".repeat(IncomingShares.MAX_TEXT_LENGTH + 500)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, huge)
        }
        val parsed = IncomingShares.parse(intent)!!
        assertEquals(IncomingShares.MAX_TEXT_LENGTH, parsed.prompt.length)
    }

    @Test
    fun parsesSingleAndMultipleStreamsWithCaptionAndDeduplication() {
        val img1 = Uri.parse("content://media/external/images/1")
        val img2 = Uri.parse("content://media/external/images/2")
        val pdf = Uri.parse("content://docs/provider/spec.pdf")

        val single = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, img1)
            putExtra(Intent.EXTRA_TEXT, "Explain this error")
            clipData = ClipData.newRawUri("img", img1)
        }
        val parsedSingle = IncomingShares.parse(single)!!
        assertEquals("Explain this error", parsedSingle.prompt)
        assertEquals(listOf(img1), parsedSingle.uris)

        val multiple = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(img1, pdf))
            clipData = ClipData.newRawUri("extra", img2).apply {
                addItem(ClipData.Item(img1))
            }
            putCharSequenceArrayListExtra(Intent.EXTRA_TEXT, arrayListOf("First note", "Second note"))
        }
        val parsedMultiple = IncomingShares.parse(multiple)!!
        assertEquals("First note\nSecond note", parsedMultiple.prompt)
        assertEquals(listOf(img1, pdf, img2), parsedMultiple.uris)
    }

    @Test
    fun dropsExternalFileUrisAndIgnoresHistoryOrClearedIntents() {
        val safeUri = Uri.parse("content://media/external/images/9")
        val unsafeUri = Uri.parse("file:///data/data/ai.lody.android/no_backup/secret.json")

        val mixed = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(unsafeUri, safeUri))
        }
        val parsedMixed = IncomingShares.parse(mixed)!!
        assertEquals(listOf(safeUri), parsedMixed.uris)
        assertTrue(parsedMixed.droppedUnsafeUris)
        assertFalse(parsedMixed.isEmpty)

        val onlyUnsafe = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, unsafeUri)
        }
        val parsedOnlyUnsafe = IncomingShares.parse(onlyUnsafe)!!
        assertTrue(parsedOnlyUnsafe.isEmpty)
        assertTrue(parsedOnlyUnsafe.droppedUnsafeUris)

        val fromHistory = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "stale share")
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        assertNull(IncomingShares.parse(fromHistory))

        val replay = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "once only")
        }
        assertNotNull(IncomingShares.parse(replay))
        IncomingShares.clear(replay)
        assertNull(IncomingShares.parse(replay))
    }

    @Test
    fun resolverGatesPlaintextReadOnlyE2eeAndReadiness() {
        val plain = Workspace("w-plain", "Plain", null, "plain", WorkspaceContentMode.PLAINTEXT)
        val e2ee = Workspace("w-e2ee", "Secret", null, "secret", WorkspaceContentMode.E2EE)
        val unknown = Workspace("w-unknown", "Pending", null, "pending", WorkspaceContentMode.UNKNOWN)
        val share = IncomingShare(prompt = "Summarize this")

        assertEquals(
            IncomingShareDecision.Wait,
            IncomingShareResolver.resolve(
                share,
                IncomingShareResolver.Context(ready = false, workspaces = listOf(plain), selectedWorkspace = plain),
            ),
        )
        assertEquals(
            IncomingShareDecision.Discard(IncomingShareFailure.NO_WORKSPACE),
            IncomingShareResolver.resolve(
                share,
                IncomingShareResolver.Context(ready = true, workspaces = emptyList(), selectedWorkspace = null),
            ),
        )
        assertEquals(
            IncomingShareDecision.Wait,
            IncomingShareResolver.resolve(
                share,
                IncomingShareResolver.Context(ready = true, workspaces = listOf(plain), selectedWorkspace = null),
            ),
        )
        assertEquals(
            IncomingShareDecision.Discard(IncomingShareFailure.ENCRYPTED_WORKSPACE),
            IncomingShareResolver.resolve(
                share,
                IncomingShareResolver.Context(ready = true, workspaces = listOf(e2ee), selectedWorkspace = e2ee),
            ),
        )
        assertEquals(
            IncomingShareDecision.Wait,
            IncomingShareResolver.resolve(
                share,
                IncomingShareResolver.Context(ready = true, workspaces = listOf(unknown), selectedWorkspace = unknown),
            ),
        )
        assertEquals(
            IncomingShareDecision.Discard(IncomingShareFailure.READ_ONLY_WORKSPACE),
            IncomingShareResolver.resolve(
                share,
                IncomingShareResolver.Context(ready = true, workspaces = listOf(plain), selectedWorkspace = plain, readOnly = true),
            ),
        )
        assertEquals(
            IncomingShareDecision.OpenCreate(plain),
            IncomingShareResolver.resolve(
                share,
                IncomingShareResolver.Context(ready = true, workspaces = listOf(plain), selectedWorkspace = plain, readOnly = false),
            ),
        )
        assertEquals(
            IncomingShareDecision.Discard(IncomingShareFailure.UNREADABLE),
            IncomingShareResolver.resolve(
                IncomingShare(prompt = "", uris = emptyList(), droppedUnsafeUris = true),
                IncomingShareResolver.Context(ready = true, workspaces = listOf(plain), selectedWorkspace = plain),
            ),
        )
    }
}
