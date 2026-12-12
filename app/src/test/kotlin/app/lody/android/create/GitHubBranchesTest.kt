package app.lody.android.create

import app.lody.android.auth.Credential
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class GitHubBranchesTest {
    @Test fun credentialsOnlyGoToTheirAudienceAndDefaultIsIncluded() = runTest {
        val calls = mutableListOf<Pair<String, String>>()
        val api = GitHubBranches { url, token, body ->
            calls += url to token
            when {
                url.contains("/convex/token") -> """{"token":"jwt"}"""
                url == "${app.lody.android.BackendEnvironment.convex}/api/action" -> {
                    assertEquals("workspace", body!!.getJSONArray("args").getJSONObject(0).getString("workspaceId"))
                    """{"status":"success","value":{"success":true,"token":"repo-token"}}"""
                }
                url.contains("/branches?") -> """[{"name":"feature"}]"""
                else -> """{"default_branch":"main"}"""
            }
        }
        val result = api.load(Credential("login"), "workspace", "Owner/Repo", 1)
        assertEquals(listOf("feature", "main"), result.names)
        assertEquals(listOf("login", "jwt", "repo-token", "repo-token"), calls.map { it.second })
        assertEquals(listOf(java.net.URI(app.lody.android.BackendEnvironment.site).host, java.net.URI(app.lody.android.BackendEnvironment.convex).host, "api.github.com", "api.github.com"), calls.map { java.net.URI(it.first).host })
        assertNull(result.nextPage)
    }
    @Test fun invalidRepositoryIsRejectedBeforeNetwork() = runTest {
        var requests = 0
        val api = GitHubBranches { _, _, _ -> requests++; error("unexpected") }
        for (repo in listOf("Owner/..", "Owner/Repo?token=x", "https://evil.test", "Owner/Repo/extra")) {
            try { api.load(Credential("login"), "workspace", repo, 1); fail() } catch (_: IllegalArgumentException) { }
        }
        assertEquals(0, requests)
    }

    @Test fun repositoriesQueriesWorkspaceReposDeduplicatesCaseInsensitivelyAndScopesCredentials() = runTest {
        val calls = mutableListOf<Pair<String, String>>()
        val api = GitHubBranches { url, token, body ->
            calls += url to token
            when {
                url.contains("/convex/token") -> """{"token":"jwt"}"""
                url == "${app.lody.android.BackendEnvironment.convex}/api/query" -> {
                    assertEquals("github:getWorkspaceRepositories", body!!.getString("path"))
                    assertEquals("ws-1", body.getJSONArray("args").getJSONObject(0).getString("workspaceId"))
                    """{"status":"success","value":[{"fullName":"LodyAI/Web"},{"fullName":"lodyai/web"},{"fullName":"LodyAI/Android"}]}"""
                }
                else -> error("unexpected $url")
            }
        }
        val repos = api.repositories(Credential("login"), "ws-1")
        assertEquals(listOf("github:LodyAI/Web", "github:LodyAI/Android"), repos.map { it.id })
        assertEquals(listOf("LodyAI/Web", "LodyAI/Android"), repos.map { it.repoFullName })
        assertTrue(repos.all { it.machineId.isEmpty() && it.rootPath.isEmpty() })
        assertEquals(listOf("login", "jwt"), calls.map { it.second })
        assertEquals(
            listOf(java.net.URI(app.lody.android.BackendEnvironment.site).host, java.net.URI(app.lody.android.BackendEnvironment.convex).host),
            calls.map { java.net.URI(it.first).host },
        )
    }

    @Test fun repositoriesReturnsEmptyOnNullAndRejectsMalformedNames() = runTest {
        val emptyApi = GitHubBranches { url, _, _ ->
            if (url.contains("/convex/token")) """{"token":"jwt"}"""
            else """{"status":"success","value":null}"""
        }
        assertEquals(emptyList<app.lody.android.runtime.CatalogProject>(), emptyApi.repositories(Credential("login"), "ws-1"))

        val badApi = GitHubBranches { url, _, _ ->
            if (url.contains("/convex/token")) """{"token":"jwt"}"""
            else """{"status":"success","value":[{"fullName":"Owner/.."}]}"""
        }
        try {
            badApi.repositories(Credential("login"), "ws-1")
            fail("expected malformed repository name to throw")
        } catch (_: IllegalStateException) {
        }
    }
}
