package app.lody.android.runtime
import app.lody.android.cloud.StreamAccess
import org.junit.Assert.*
import org.junit.Test
class GrantTopologyTest {
 private fun access(suffix: String?) = StreamAccess("workspace","https://api.example.org",suffix)
 private fun grant(gateway: String = "https://api.example.org", suffix: String? = null) =
  ShortLivedGrant("token",gateway,600,shardHostSuffix=suffix)
 @Test fun matchingGatewayAndShardSuffixKeepTheRunningRuntime() {
  assertFalse(grantChangesTopology(access("streams.example.org"),grant(suffix="streams.example.org")))
  assertFalse(grantChangesTopology(access(null),grant()))
 }
 @Test fun normalizedGatewayAndShardSuffixStillMatch() {
  assertFalse(grantChangesTopology(access("streams.example.org"),grant(gateway="https://API.Example.ORG/",suffix="Streams.Example.ORG")))
 }
 @Test fun rotatedOrNewShardSuffixRequiresANewRuntime() {
  assertTrue(grantChangesTopology(access("a.example.org"),grant(suffix="b.example.org")))
  assertTrue(grantChangesTopology(access(null),grant(suffix="streams.example.org")))
  assertTrue(grantChangesTopology(access("streams.example.org"),grant()))
 }
 @Test fun invalidShardSuffixesOnBothSidesDoNotForceAReselect() {
  assertFalse(grantChangesTopology(access("bad..example.org"),grant(suffix="localhost")))
 }
 @Test fun addingOrWithdrawingTheTokyoOfferRequiresANewRuntime() {
  val gateway = "https://api.streams-api-x.loro.dev"
  val plain = StreamAccess("workspace", gateway)
  val routed = StreamAccess("workspace", gateway, routes = listOf("tokyo"))
  val offered = ShortLivedGrant("token", gateway, 600, routeCandidates = listOf("tokyo"))
  val withdrawn = ShortLivedGrant("token", gateway, 600)
  assertTrue(grantChangesTopology(plain, offered))
  assertTrue(grantChangesTopology(routed, withdrawn))
  assertFalse(grantChangesTopology(routed, offered))
  // Adding GCP to the offer changes the allowlist as well.
  assertTrue(grantChangesTopology(routed, ShortLivedGrant("token", gateway, 600, routeCandidates = listOf("tokyo", "gcp"))))
  // An offer for a gateway that cannot route is not a topology change.
  assertFalse(grantChangesTopology(access(null), ShortLivedGrant("token", "https://api.example.org", 600, routeCandidates = listOf("tokyo"))))
 }
 @Test fun changedGatewayRequiresANewRuntime() {
  assertTrue(grantChangesTopology(access("streams.example.org"),grant(gateway="https://other.example.org",suffix="streams.example.org")))
 }
}
