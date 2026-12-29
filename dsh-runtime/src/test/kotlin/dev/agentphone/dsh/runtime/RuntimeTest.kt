package dev.agentphone.dsh.runtime
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class RuntimeTest {
 @Test fun descriptorIsOrdinaryAndRouteOnlyRecognizesLaunch(){ val d=DshAppDescriptor(); assertEquals("DeepSeek Harness",d.displayName); assertEquals(LaunchRoute.DSH_WEB,routeFor(d,d.appId)); assertEquals(LaunchRoute.ORDINARY,routeFor(d,dev.agentphone.contracts.AppId("other"))) }
 @Test fun environmentNeverDisablesTls(){ val dir=Files.createTempDirectory("dsh").toFile(); val e=buildEnvironment(RuntimeLayout(File(dir,"h"),File(dir,"r"),File(dir,"w"),File(dir,"t")),"http://127.0.0.1","secret"); assertEquals("secret",e.values["MCP_TOKEN"]); assertNotEquals("0",e.values["NODE_TLS_REJECT_UNAUTHORIZED"]) }
 @Test fun manifestReportsMissingAndAbi(){ val v=ManifestVerifier("arm64").verify(File("/missing"),RuntimeManifest("1","x",listOf(RuntimeFile("a",1,"a")),"s","l")); assertFalse(v.valid); assertTrue(v.issues.any{it.code=="ABI_MISMATCH"});assertTrue(v.issues.any{it.code=="MISSING"}) }
 @Test fun presetAndLinkFallbackRules(){ assertEquals(1,validatePresets(listOf(Preset("tool-document",listOf("missing"))),emptySet()).size); val d=Files.createTempDirectory("link").toFile();val s=File(d,"a").also{it.writeText("x")};val r=linkOrCopy(s,File(d,"b"));assertTrue(r.destination.isFile) }
 @Test fun migrationIsIdempotentForCurrentVersion(){val d=Files.createTempDirectory("mig").toFile();val r=MigrationRunner(d,emptyList()).run(2,1);assertTrue(r.success);assertEquals(2,r.version)}
 @Test fun lifecycleReportsMissingAssetsAndDoesNotInventWebHealth(){
  val launcher=object:ProcessLauncher{override fun launch(env:Map<String,String>,port:Int,token:String)=ProcessHandle(1,"s");override fun stop(handle:ProcessHandle){};override fun isAlive(handle:ProcessHandle)=true}
  val notReady=DshLifecycle(launcher); assertTrue(notReady.start(mapOf("MCP_TOKEN" to "t")).get() is RuntimeState.Failed)
  val ready=DshLifecycle(launcher,assetsReady={true}); assertTrue(ready.start(mapOf("MCP_TOKEN" to "t")).get() is RuntimeState.Running); assertFalse(ready.lastHealth.web);assertFalse(ready.lastHealth.model)
 }
 @Test fun workspaceRestoresAndCaMissingIsExplicit(){
  val root=Files.createTempDirectory("workspace").toFile(); val first=WorkspaceRegistry(root); first.workspace("session-a"); val second=WorkspaceRegistry(root); second.restore(); assertEquals(File(root,"session-a"),second.snapshot()["session-a"]); assertEquals("CA_MISSING",validateCa(File(root,"missing")).code)
 }
 @Test fun linkFallbackCanRejectUnverifiedCopy() {
  val dir = Files.createTempDirectory("link-check").toFile()
  val src = File(dir, "asset").also { it.writeText("payload") }
  val dst = File(dir, "copy")
  var checked = false
  assertThrows(IOException::class.java) {
   linkOrCopy(src, dst, link = { _, _ -> throw IOException("hard links unavailable") }) { temp ->
    assertNotEquals(dst, temp)
    assertEquals(dir, temp.parentFile)
    assertEquals("payload", temp.readText())
    checked = true
    false
   }
  }
  assertTrue(checked)
  assertFalse(dst.exists())
  assertEquals(listOf(src), dir.listFiles()!!.toList())
 }

 @Test fun failedHardLinkVerificationRemovesOnlyDestinationWithoutRetry() {
  val dir = Files.createTempDirectory("link-verify").toFile()
  val src = File(dir, "asset").also { it.writeText("payload") }
  val dst = File(dir, "link")
  var checked = false
  assertThrows(IOException::class.java) {
   linkOrCopy(src, dst, copy = { _, _ -> fail("unexpected copy fallback") },
    link = { from, to -> to.writeBytes(from.readBytes()) }) {
    assertEquals(dst, it)
    assertEquals("payload", it.readText())
    checked = true
    false
   }
  }
  assertTrue(checked)
  assertFalse(dst.exists())
  assertEquals("payload", src.readText())
 }

 @Test fun linkFallbackPublishesVerifiedCopyAndRejectsLocks() {
  val dir = Files.createTempDirectory("link-success").toFile()
  val src = File(dir, "asset").also { it.writeText("payload") }
  val dst = File(dir, "copy")
  val result = linkOrCopy(src, dst, link = { _, _ -> throw UnsupportedOperationException() }) {
   !dst.exists() && it.readText() == "payload"
  }
  assertFalse(result.usedHardLink)
  assertEquals("payload", dst.readText())
  val lock = File(dir, ".lock")
  assertThrows(IllegalArgumentException::class.java) { linkOrCopy(src, lock) }
  assertThrows(IllegalArgumentException::class.java) { linkOrCopy(lock, dst) }
 }

 @Test fun lifecycleReusesLiveSessionAndReportsDeath(){
  val launcher=object:ProcessLauncher{var alive=true;override fun launch(env:Map<String,String>,port:Int,token:String)=ProcessHandle(1,"session");override fun stop(handle:ProcessHandle){alive=false};override fun isAlive(handle:ProcessHandle)=alive}
  val runtime=DshLifecycle(launcher,assetsReady={true}); assertTrue(runtime.start(mapOf("MCP_TOKEN" to "t")).get() is RuntimeState.Running);assertTrue(runtime.reconnect("session"));assertTrue(runtime.processDied() is RuntimeState.Failed);assertFalse(runtime.reconnect("session"))
 }
 @Test fun verifierRejectsEscapingManifestPaths(){
  val root=Files.createTempDirectory("manifest").toFile(); val outside=File(root.parentFile,"${root.name}-outside").also{it.writeText("x")}; val hash=java.security.MessageDigest.getInstance("SHA-256").digest(outside.readBytes()).joinToString(""){"%02x".format(it)}
  val r=ManifestVerifier("abi").verify(root,RuntimeManifest("1","abi",listOf(RuntimeFile("../${outside.name}",outside.length(),hash)),"src","license"));assertTrue(r.issues.any{it.code=="PATH_INVALID"})
 }

 @Test fun workspaceRejectsTraversalAndSkipsInvalidRestoredSessions() {
  val root = Files.createTempDirectory("workspace").toFile()
  val registry = WorkspaceRegistry(root)
  for (id in listOf("", ".", "..", "../escape", "a/b", "a\\b", "a..b")) {
   assertThrows(IllegalArgumentException::class.java) { registry.workspace(id) }
  }
  assertTrue(root.listFiles()!!.isEmpty())
  File(root, "a..b").mkdir()
  registry.restore()
  assertTrue(registry.snapshot().isEmpty())
 }

 @Test fun environmentAllowsOnlyLoopbackAndLeavesCaChecksToValidateCa() {
  val root = Files.createTempDirectory("env").toFile()
  val layout = RuntimeLayout(File(root, "h"), File(root, "r"), File(root, "w"), File(root, "t"))
  for (endpoint in listOf("http://localhost.example.org", "https://127.0.0.1@example.org", "http://[::2]", "file:///tmp/mcp", "localhost")) {
   assertThrows(IllegalArgumentException::class.java) { buildEnvironment(layout, endpoint, "secret") }
  }
  assertFalse(layout.home.exists())
  for (endpoint in listOf("http://127.0.0.1:123/mcp", "http://localhost/mcp", "https://[::1]:443/mcp")) {
   val env = buildEnvironment(layout, endpoint, "secret")
   assertEquals(endpoint, env.values["MCP_ENDPOINT"])
   assertEquals("CA_MISSING", validateCa(File(env.values.getValue("NODE_EXTRA_CA_CERTS"))).code)
  }
 }

 @Test fun generationPointerFallsBackAndSwitchesBetweenCompleteGenerations() {
  val dir = Files.createTempDirectory("publish").toFile()
  val root = File(dir, "runtime")
  val staging = File(dir, "staging").apply { mkdir() }
  val asset = File(staging, "asset").apply { writeText("first") }
  val fallback = AtomicGenerationPublisher(root) { _, _ -> throw IOException("no symlinks") }
  val publisher = AtomicGenerationPublisher(root)
  val valid = ManifestVerification(emptyList())
  assertNull(publisher.currentGeneration())
  assertTrue(fallback.publish(staging) { valid })
  val first = publisher.currentGeneration()!!
  val pointer = File(root, "current")
  assertFalse(Files.isSymbolicLink(pointer.toPath()))
  assertEquals(first, File(pointer.readText()).canonicalFile)
  assertTrue(File(first, "COMPLETE").isFile)

  asset.writeText("second")
  assertTrue(publisher.publish(staging) { valid })
  val second = fallback.currentGeneration()!!
  assertNotEquals(first, second)
  assertEquals("first", File(first, "asset").readText())
  assertEquals("second", File(second, "asset").readText())
  if (Files.isSymbolicLink(pointer.toPath())) assertEquals(second, pointer.canonicalFile)
  assertTrue(fallback.publish(staging) { valid })
  assertFalse(Files.isSymbolicLink(pointer.toPath()))
  assertNotEquals(second, publisher.currentGeneration()!!)
 }

 @Test fun targetMustPassVerificationBeforeCompleteOrSwitch() {
  val dir = Files.createTempDirectory("publish-check").toFile()
  val root = File(dir, "runtime")
  val staging = File(dir, "staging").apply { mkdir() }
  File(staging, "asset").writeText("data")
  val publisher = AtomicGenerationPublisher(root)
  val valid = ManifestVerification(emptyList())
  assertTrue(publisher.publish(staging) { valid })
  val previous = publisher.currentGeneration()!!
  File(staging, "COMPLETE").writeText("stale")
  val checked = mutableListOf<File>()
  assertFalse(publisher.publish(staging) { candidate ->
   checked.add(candidate)
   if (candidate == staging) valid else {
    assertFalse(File(candidate, "COMPLETE").exists())
    assertEquals("data", File(candidate, "asset").readText())
    ManifestVerification(listOf(ManifestIssue("asset", "HASH_MISMATCH", "bad copy")))
   }
  })
  assertEquals(2, checked.size)
  assertEquals(staging, checked.first())
  assertEquals(root, checked.last().parentFile)
  assertFalse(checked.last().exists())
  assertEquals(previous, publisher.currentGeneration())
 }

 @Test fun migrationGapFailsBeforeAnyAction() {
  val root = Files.createTempDirectory("gap").toFile()
  val version = File(root, "VERSION").apply { writeText("1") }
  val runner = MigrationRunner(root, listOf(
   Migration(1, 2) { _, _ -> fail("incomplete plan") },
   Migration(3, 4) { _, _ -> fail("missing 2 to 3") },
  ))
  assertEquals(MigrationResult(false, 1, false), runner.run(1, 4))
  assertEquals(MigrationResult(false, 1, false), runner.run(1, 3))
  assertEquals("1", version.readText())
 }

 @Test fun migrationRunsInOrderAndRemovesBackupOnSuccess() {
  val root = Files.createTempDirectory("migration").toFile()
  File(root, "VERSION").writeText("1")
  val steps = mutableListOf<Int>()
  lateinit var backup: File
  val runner = MigrationRunner(root, listOf(
   Migration(2, 3) { _, saved -> steps.add(2); assertEquals("1", File(saved, "VERSION").readText()) },
   Migration(1, 2) { _, saved -> steps.add(1); backup = saved },
  ))
  assertEquals(MigrationResult(true, 3, false), runner.run(1, 3))
  assertEquals(listOf(1, 2), steps)
  assertEquals("3", File(root, "VERSION").readText())
  assertFalse(backup.exists())
 }

 @Test fun failedMigrationRestoresPreviousData() {
  val root = Files.createTempDirectory("rollback").toFile()
  val data = File(root, "data").apply { writeText("old") }
  val runner = MigrationRunner(root, listOf(Migration(1, 2) { _, _ ->
   data.writeText("new")
   throw IOException("failed")
  }))
  assertEquals(MigrationResult(false, 1, true), runner.run(1, 2))
  assertEquals("old", data.readText())
 }
}
