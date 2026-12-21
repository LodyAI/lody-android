package app.lody.android.cloud
import org.junit.Assert.*
import org.junit.Test
class StreamAccessTest {
 @Test fun tokyoRouteRequiresAGrantOfferOfficialGatewayAndAuthorizedScope() {
  val gateway = "https://api.streams-api-x.loro.dev"
  val proxy = "https://tokyo-streams.lody.ai"
  val url = "$proxy/ds/lody/workspace:meta"
  val access = StreamAccess("workspace", gateway, routes = listOf("tokyo"))
  assertTrue(access.allows(url, "POST"))
  assertFalse(access.allows("$proxy/ds/lody/other:meta", "POST"))
  assertFalse(StreamAccess("workspace", gateway).allows(url, "POST"))
  assertFalse(StreamAccess("workspace", "https://example.org", routes = listOf("tokyo", "gcp")).allows(url, "POST"))
  assertTrue(access.allowsHealth("$proxy/readyz", "GET", emptyMap()))
  assertFalse(access.allowsHealth("$proxy/readyz", "GET", mapOf("Authorization" to "test")))
  assertTrue(access.allowsWebSocketProbe("$proxy/ds/ws", "GET", emptyMap()))
  assertFalse(access.allowsWebSocketProbe("$proxy/ds/ws", "GET", mapOf("Cookie" to "test")))
  assertTrue(access.connectSources.contains(proxy))
  val disabled = StreamAccess("workspace", gateway)
  assertFalse(disabled.allowsWebSocketProbe("$proxy/ds/ws", "GET", emptyMap()))
  assertFalse(disabled.allows(url, "GET"))
  assertFalse(disabled.connectSources.contains(proxy))
  // GCP stays closed unless the grant offers it too.
  assertFalse(access.allows("https://streams-api.loro.dev/ds/lody/workspace:meta", "GET"))
  assertFalse(access.connectSources.contains("streams-api.loro.dev"))
 }

 @Test fun gcpRouteOpensOnlyItsOwnOriginWhenTheGrantOffersIt() {
  val gateway = "https://api.streams-api-x.loro.dev"
  val gcp = "https://streams-api.loro.dev"
  val access = StreamAccess("workspace", gateway, routes = listOf("gcp", "unknown"))
  assertEquals(setOf("gcp"), access.offeredRoutes)
  assertTrue(access.allows("$gcp/ds/lody/workspace:meta", "POST"))
  assertTrue(access.allowsHealth("$gcp/readyz", "GET", emptyMap()))
  assertTrue(access.allowsWebSocketProbe("$gcp/ds/ws", "GET", emptyMap()))
  assertTrue(access.connectSources.split(' ').containsAll(listOf(gcp, "wss://streams-api.loro.dev")))
  assertFalse(access.allows("https://tokyo-streams.lody.ai/ds/lody/workspace:meta", "GET"))
  assertFalse(access.connectSources.contains("tokyo-streams.lody.ai"))
  assertEquals(setOf("gcp", "tokyo"), StreamAccess("workspace", gateway, routes = listOf("tokyo", "gcp")).offeredRoutes)
 }

 @Test fun cspSourcesIncludeOnlyTheValidatedGrantAndItsSecureWebSocketOrigin() {
  assertEquals("https://api.streams-api-x.loro.dev wss://api.streams-api-x.loro.dev",
   StreamAccess("workspace", "https://API.streams-api-x.loro.dev/").connectSources)
  for (origin in listOf("http://streams.example.org", "https://evil@example.org", "https://streams.example.org/path", "https://streams.example.org:8443")) {
   assertThrows(IllegalArgumentException::class.java) { StreamAccess("workspace", origin) }
  }
 }

 @Test fun permitsOnlyExactGrantOriginAndScopedCatalogReads() {
  val access=StreamAccess("workspace","https://streams.example.org")
  assertTrue(access.allows("https://streams.example.org/ds/lody/workspace%3Ameta/bootstrap","GET"))
  assertTrue(access.allows("https://streams.example.org/ds/lody/workspace%3Amf%3Amachine?offset=3&live=long-poll","GET"))
  for(url in listOf("https://evil.example.org/ds/lody/workspace%3Ameta","https://streams.example.org/ds/lody/other%3Ameta","https://streams.example.org/ds/lody/workspace%3Arpc","https://streams.example.org/script.js","http://streams.example.org/ds/lody/workspace%3Ameta"))assertFalse(url,access.allows(url,"GET"))
  assertTrue(access.allows("https://streams.example.org/ds/lody/workspace%3Amf%3Amachine","POST"))
 }
 @Test fun permitsOnlyTheCredentialFreeWebSocketProbeOfTheGrantOrigin() {
  val access=StreamAccess("workspace","https://streams.example.org")
  assertTrue(access.allowsWebSocketProbe("https://streams.example.org/ds/ws","GET",emptyMap()))
  assertFalse(access.allowsWebSocketProbe("https://streams.example.org/ds/ws","GET",mapOf("authorization" to "Bearer grant")))
  for(url in listOf("https://streams.example.org/ds/ws?x=1","https://evil.example.org/ds/ws","https://streams.example.org/ds/ws/","https://streams.example.org/ds/lody/workspace%3Ameta"))assertFalse(url,access.allowsWebSocketProbe(url,"GET",emptyMap()))
  assertFalse(access.allowsWebSocketProbe("https://streams.example.org/ds/ws","POST",emptyMap()))
  assertFalse(access.allowsWebSocketProbe("https://streams.example.org/ds/ws","OPTIONS",emptyMap()))
  assertFalse(access.allows("https://streams.example.org/ds/ws","GET"))
 }
 @Test fun permitsValidatedShardOriginsOnlyForScopedLodyStreams() {
  val access=StreamAccess("workspace","https://api.streams-api-x.loro.dev","streams-api-x.loro.dev")
  assertEquals("streams-api-x.loro.dev",access.shardHostSuffix)
  assertTrue(access.connectSources.contains("https://control-a.streams-api-x.loro.dev"))
  assertTrue(access.connectSources.contains("https://write-d.streams-api-x.loro.dev"))
  assertTrue(access.connectSources.contains("https://api-b.streams-api-x.loro.dev"))
  assertTrue(access.connectSources.contains("https://presence.streams-api-x.loro.dev"))
  assertTrue(access.allows("https://control-a.streams-api-x.loro.dev/ds/lody/workspace%3Ameta/bootstrap","GET"))
  assertTrue(access.allows("https://write-a.streams-api-x.loro.dev/ds/lody/workspace%3As%3Asession-1","POST"))
  assertTrue(access.allows("https://api-a.streams-api-x.loro.dev/ds/lody/workspace%3Amf%3Amachine","GET"))
  assertTrue(access.allows("https://presence.streams-api-x.loro.dev/ds/lody/workspace%3Ameta?ephemeral=presence","GET"))
  assertFalse(access.allows("https://evil-a.streams-api-x.loro.dev/ds/lody/workspace%3Ameta","GET"))
  assertFalse(access.allows("https://control-a.streams-api-x.loro.dev/ds/lody/other%3Ameta","GET"))
  assertFalse(access.allowsWebSocketProbe("https://control-a.streams-api-x.loro.dev/ds/ws","GET",emptyMap()))
  for (bad in listOf("", ".streams-api-x.loro.dev", "localhost", "bad..example.org", "example.org/path", "user@example.org", "streams.local")) {
   val ignored = StreamAccess("workspace", "https://api.streams-api-x.loro.dev", bad)
   assertNull(bad, ignored.shardHostSuffix)
   assertEquals("https://api.streams-api-x.loro.dev wss://api.streams-api-x.loro.dev", ignored.connectSources)
  }
 }
 @Test fun permitsWorkspaceSessionReadsOnly() {
  val access=StreamAccess("workspace","https://streams.example.org")
  assertTrue(access.allows("https://streams.example.org/ds/lody/workspace%3As%3Asession-1/bootstrap","GET"))
  assertFalse(access.allows("https://streams.example.org/ds/lody/other%3As%3Asession-1","GET"))
  assertFalse(access.allows("https://streams.example.org/ds/lody/workspace%3As%3Asession-1","DELETE"))
 }
 @Test fun permitsRoostBidirectionalHistoryWithoutBootstrapDeleteOrLegacyBuckets() {
  val origin = "https://api.streams-api-x.loro.dev"
  val access = StreamAccess("workspace", origin, "streams-api-x.loro.dev")
  val roostStream = "$origin/ds/lody/workspace%3Ash%3Asession-1"
  for (method in listOf("GET", "HEAD", "OPTIONS", "PUT", "POST")) {
   assertTrue(method, access.allows(roostStream, method))
  }
  assertTrue(access.allows("https://write-d.streams-api-x.loro.dev/ds/lody/workspace%3Ash%3Asession-1", "POST"))
  assertTrue(access.allows("https://control-a.streams-api-x.loro.dev/ds/lody/workspace%3Ash%3Asession-1", "GET"))
  assertFalse(access.allows(roostStream, "DELETE"))
  assertFalse(access.allows("$roostStream/bootstrap", "GET"))
  assertFalse(access.allows("$roostStream/bootstrap", "POST"))
  assertFalse(access.allows("$origin/ds/lody/other%3Ash%3Asession-1", "GET"))
  val legacySuffix = "%3Arh%3Amachine%3Asession%3A${"A".repeat(43)}%3Aroot"
  assertFalse(access.allows("$origin/ds/lody-rh/workspace$legacySuffix", "GET"))
  assertFalse(access.allows("$origin/ds/lody-ec/workspace%3Ash%3Asession-1", "GET"))
 }
 @Test fun permitsCreationAndProviderAppendsButNotOtherWorkspaceWrites() {
  val access=StreamAccess("workspace","https://streams.example.org")
  for ((stream,method) in listOf("workspace:mf:m" to "POST", "workspace:meta" to "POST", "workspace:s:s1" to "PUT", "workspace:s:s1" to "POST", "workspace:rpc:req:m" to "POST", "workspace:rpc:res:m:r" to "PUT", "workspace:rpc:res:m:r" to "GET", "workspace:wf:workspace" to "GET", "workspace:wf:workspace" to "POST", "workspace:wf:workspace" to "PUT", "workspace:shortcut-index" to "GET", "workspace:shortcut-index" to "POST", "workspace:shortcut-index" to "PUT", "workspace:shortcut:doc-1" to "GET", "workspace:shortcut:doc-1" to "POST", "workspace:shortcut:doc-1" to "PUT")) assertTrue(access.allows("https://streams.example.org/ds/lody/$stream",method))
  for ((stream,method) in listOf("other:s:s1" to "POST", "workspace:mf:m" to "PUT", "workspace:mf:m" to "DELETE", "other:mf:m" to "POST", "workspace:mf:m/bootstrap" to "POST", "workspace:meta" to "PUT", "workspace:rpc:req:m" to "GET", "workspace:rpc:res:m:r" to "POST", "workspace:s:s1/bootstrap" to "POST", "workspace:wf:workspace" to "DELETE", "other:wf:workspace" to "GET", "workspace:wf:other" to "GET", "other:shortcut-index" to "GET", "workspace:shortcut-index" to "DELETE", "other:shortcut:doc-1" to "PUT", "workspace:shortcut:doc-1" to "DELETE", "shortcut-index:workspace:u1:private" to "GET", "shortcut-index:workspace:u1:workspace" to "GET", "shortcut-index:other:u1:private" to "GET", "shortcut-index:workspace:u1:public" to "GET", "shortcut-index:workspace:u1:workspace" to "POST", "shortcut-index:workspace:u1:private" to "PUT", "shortcut-body:doc-1" to "GET", "shortcut-body:doc-1" to "POST", "shortcut-body:doc-1" to "PUT", "shortcut-body:doc-1" to "DELETE")) assertFalse(access.allows("https://streams.example.org/ds/lody/$stream",method))
 }
 @Test fun permitsScheduleRegistryAndDocumentsInsideTheWorkspace() {
  val access=StreamAccess("workspace","https://streams.example.org")
  for ((stream,method) in listOf("workspace%3Asr" to "GET", "workspace%3Asr" to "POST", "workspace%3Asr" to "PUT", "workspace%3Asr/bootstrap" to "GET", "workspace%3Aschedule%3As1" to "PUT", "workspace%3Aschedule%3As1" to "POST", "workspace%3Aschedule%3As1" to "GET")) assertTrue("$stream $method", access.allows("https://streams.example.org/ds/lody/$stream",method))
  for ((stream,method) in listOf("workspace%3Asr" to "DELETE", "other%3Asr" to "GET", "other%3Aschedule%3As1" to "PUT", "workspace%3Aschedule%3As1" to "DELETE", "workspace%3Aschedule%3Aa%3Ab" to "PUT", "workspace%3Aschedule%3As1/bootstrap" to "POST")) assertFalse("$stream $method", access.allows("https://streams.example.org/ds/lody/$stream",method))
 }
 @Test fun permitsTodayDailyNoteStreamsInsideWorkspaceAndBlocksDeletesOrCrossWorkspace() {
  val access = StreamAccess("workspace", "https://streams.example.org")
  val localEncoded = "workspace%3Atd%3Alocal%253Aabc%3A2026-11-30"
  for ((path, method) in listOf(
   "$localEncoded" to "GET",
   "$localEncoded" to "OPTIONS",
   "$localEncoded" to "PUT",
   "$localEncoded" to "POST",
   "$localEncoded/bootstrap" to "GET",
   "workspace%3Atd%3Auser-1%3A2026-01-05" to "POST",
  )) {
   assertTrue("$path $method", access.allows("https://streams.example.org/ds/lody/$path", method))
  }
  for ((path, method) in listOf(
   "$localEncoded" to "DELETE",
   "$localEncoded/bootstrap" to "POST",
   "other%3Atd%3Alocal%253Aabc%3A2026-11-30" to "GET",
   "other%3Atd%3Alocal%253Aabc%3A2026-11-30" to "PUT",
   "workspace%3Atd%3Alocal%3Aabc%3A2026-11-30" to "GET",
   "workspace%3Atd%3Auser-1%3A2026-11-3" to "GET",
   "workspace%3Atd%3A%3A2026-11-30" to "GET",
  )) {
   assertFalse("$path $method", access.allows("https://streams.example.org/ds/lody/$path", method))
  }
 }
 @Test fun rejectsCredentialsPortsPrivateAddressesAndUntrustedPathInGrant() {
  for(url in listOf("http://streams.example.org","https://user@streams.example.org","https://127.0.0.1","https://localhost","https://streams.example.org:8080","https://streams.example.org/path","https://streams.example.org?secret=x"))assertThrows(IllegalArgumentException::class.java){StreamAccess("workspace",url)}
 }
}
