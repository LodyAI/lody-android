package app.lody.android.home

import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class WorkspaceMembersTest {
    private fun member(id: String, role: String) = JSONObject().put("id", "m-$id").put("userId", id).put("role", role)
        .put("user", JSONObject().put("id", id).put("name", id.uppercase()).put("email", "$id@example.com").put("image", "http://insecure/$id.png"))

    /** A synthetic workspace served one member per page, as Better Auth's paged list-members. */
    private val members = listOf(member("owner", "owner"), member("me", "admin"), member("ann", "member"))
    private val invitations = JSONArray()
        .put(JSONObject().put("id", "i-live").put("email", "new@example.com").put("role", "admin").put("status", "pending").put("expiresAt", "2999-01-01T00:00:00.000Z"))
        .put(JSONObject().put("id", "i-old").put("email", "old@example.com").put("role", "member").put("status", "pending").put("expiresAt", "2000-01-01T00:00:00.000Z"))
        .put(JSONObject().put("id", "i-done").put("email", "done@example.com").put("role", "member").put("status", "accepted"))

    private val call: WorkspaceMembersCall = { method, path, _ ->
        assertEquals("GET", method)
        when {
            path.startsWith("/organization/list-members?organizationId=w&limit=100&offset=") -> {
                val offset = path.substringAfterLast('=').toInt()
                JSONObject().put("members", JSONArray().apply { members.getOrNull(offset)?.let { put(it) } }).put("total", members.size).toString()
            }
            path == "/organization/list-invitations?organizationId=w" -> invitations.toString()
            else -> error("unexpected $path")
        }
    }

    @Test
    fun `members read every page with membership ids, listing the signed-in member first and only live pending invitations`() = runTest {
        val team = WorkspaceMembersCloud.team("w", call)
        assertEquals(listOf("m-me", "m-owner", "m-ann"), team.sorted("me").map { it.id })
        assertNull("Avatars stay HTTPS only", team.members.first().image)
        assertEquals(listOf("i-live"), team.pending(Instant.parse("2026-11-30T00:00:00Z")).map { it.id })
        assertEquals("https://lody.ai/invite/i-live", team.invitations.first().link)
    }

    @Test
    fun `admins manage other non-owner members, never owners, themselves or encrypted workspaces`() = runTest {
        val team = WorkspaceMembersCloud.team("w", call)
        val (owner, me, ann) = listOf("owner", "me", "ann").map { id -> team.members.first { it.userId == id } }
        assertTrue(team.canManage(ann, "me", encrypted = false))
        assertFalse(team.canManage(owner, "me", encrypted = false))
        assertFalse(team.canManage(me, "me", encrypted = false))
        assertFalse(team.canManage(ann, "me", encrypted = true))
        assertFalse("Members do not manage", team.canManage(me, "ann", encrypted = false))
        assertTrue(team.canInvite("me", encrypted = false))
        assertFalse(team.canInvite("ann", encrypted = false))
        assertTrue(team.canLeave("ann", encrypted = false))
        assertFalse("The owner cannot leave", team.canLeave("owner", encrypted = false))
        assertFalse(team.canLeave("ann", encrypted = true))
    }

    @Test
    fun `a refused invite reports the server code so the member limit is explained`() {
        assertEquals("free_workspace_member_limit_reached",
            WorkspaceMembersCloud.failure(403, """{"code":"free_workspace_member_limit_reached","message":"limit"}""").code)
        assertEquals("request_failed", WorkspaceMembersCloud.failure(500, "<html>").code)
        assertEquals("unauthorized", WorkspaceMembersCloud.failure(401, "").code)
    }
}
