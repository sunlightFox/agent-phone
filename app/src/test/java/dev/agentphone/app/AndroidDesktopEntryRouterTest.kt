package dev.agentphone.app

import dev.agentphone.catalog.BuiltInApps
import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapError
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapSource
import dev.agentphone.contracts.BootstrapState
import dev.agentphone.contracts.IconSource
import dev.agentphone.contracts.LaunchOrigin
import dev.agentphone.contracts.LaunchRequest
import dev.agentphone.contracts.LaunchResult
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.EngineStatus
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.InstallResult
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSource
import dev.agentphone.engine.api.RegistryEntry
import dev.agentphone.engine.api.RegistryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidDesktopEntryRouterTest {
    @Test
    fun manualLaunchInstallsHostReferenceBeforeOpeningInForeground() {
        val fixture = Fixture(state = BootstrapState(guestId, BootstrapPhase.READY))

        assertEquals(LaunchResult.Accepted(guestId), fixture.route())
        assertEquals(hostLaunchCalls(guestId, OpenMode.MANUAL_FOREGROUND), fixture.engine.calls)
    }

    @Test
    fun agentLaunchOpensOnlyOffscreen() {
        val fixture = Fixture()

        assertEquals(LaunchResult.Accepted(guestId), fixture.route(origin = LaunchOrigin.AGENT_OFFSCREEN))
        assertEquals(hostLaunchCalls(guestId, OpenMode.AGENT_OFFSCREEN), fixture.engine.calls)
    }

    @Test
    fun agentWithoutLeaseDoesNotOpen() {
        val engine = FakeEngine()
        val router = AndroidDesktopEntryRouter({ hostRecord() }, { null }, engine, { true })
        val result = router.route(LaunchRequest(guestId, LaunchOrigin.AGENT_OFFSCREEN))
        assertEquals("UNSUPPORTED_MODE", (result as LaunchResult.Failed).code)
        assertTrue(engine.calls.isEmpty())
    }

    @Test
    fun sameHostSourceUsesSameRouteForBuiltInsAndOtherApps() {
        for (appId in appIds) {
            val fixture = Fixture(record = hostRecord(appId))

            assertEquals(LaunchResult.Accepted(appId), fixture.route(appId))
            assertEquals(hostLaunchCalls(appId, OpenMode.MANUAL_FOREGROUND), fixture.engine.calls)
        }
    }

    @Test
    fun manualLocalRuntimeUsesGatewayAndAgentNeverCallsIt() {
        for (appId in appIds) {
            val calls = mutableListOf<AppId>()
            val fixture = Fixture(record = hostRecord(appId).copy(source = BootstrapSource.LOCAL_RUNTIME),
                localRuntime = LocalRuntimeGateway { calls += it; LaunchResult.Accepted(it) })

            assertEquals(LaunchResult.Accepted(appId), fixture.route(appId))
            assertTrue(fixture.route(appId, LaunchOrigin.AGENT_OFFSCREEN) is LaunchResult.Unsupported)
            assertEquals(listOf(appId), calls)
            assertTrue(fixture.engine.calls.isEmpty())
        }
    }

    @Test
    fun localRuntimeGatewayFailureKeepsCodeAndMessage() {
        val failure = LaunchResult.Failed(guestId, "HOST_OPEN_FAILED", "无法打开本地运行时窗口")
        val fixture = Fixture(record = hostRecord().copy(source = BootstrapSource.LOCAL_RUNTIME),
            localRuntime = LocalRuntimeGateway { failure })
        assertEquals(failure, fixture.route())
        assertTrue(fixture.engine.calls.isEmpty())
    }

    @Test
    fun missingRecordReportsUnknownAppBeforeQueryingStateOrEngine() {
        val engine = FakeEngine()
        val router = AndroidDesktopEntryRouter(
            findRecord = { null },
            findState = { error("State must not be queried for an unknown app") },
            engine = engine,
            isFile = { false },
        )

        val result = router.route(LaunchRequest(guestId, LaunchOrigin.MANUAL_DESKTOP))

        assertTrue(result is LaunchResult.Failed)
        val failure = result as LaunchResult.Failed
        assertEquals("UNKNOWN_APP", failure.code)
        assertEquals(guestId, failure.appId)
        assertTrue(failure.message.isNotBlank())
        assertTrue(engine.calls.isEmpty())
    }

    @Test
    fun recordReadinessIsRequiredEvenIfStateIsReadyOrAbsent() {
        for (state in listOf(null, BootstrapState(guestId, BootstrapPhase.READY))) {
            val fixture = Fixture(record = hostRecord().copy(ready = false), state = state)

            fixture.assertNotReady(state?.phase?.name ?: "未记录")
        }
    }

    @Test
    fun nonReadyBootstrapPhaseBlocksEvenAReadyRecordAndReportsError() {
        val error = BootstrapError("VERIFY_FAILED", "校验失败，请重试", retryable = true)
        val states = listOf(
            BootstrapState(guestId, BootstrapPhase.ACQUIRING),
            BootstrapState(guestId, BootstrapPhase.FAILED, error = error),
            BootstrapState(guestId, BootstrapPhase.USER_REMOVED),
        )

        for (state in states) {
            Fixture(state = state).assertNotReady(state.phase.name, state.error?.message)
        }
    }

    @Test
    fun registeredVersionIsReusedWhenMatchingOrCatalogVersionIsUnknown() {
        for (version in listOf(null, 5L)) {
            val fixture = Fixture(record = hostRecord().copy(versionCode = version))
            fixture.engine.currentStatus = registered(versionCode = 5L)

            assertEquals(LaunchResult.Accepted(guestId), fixture.route())
            assertEquals(
                listOf(StatusCall(guestId), OpenCall(guestId, OpenMode.MANUAL_FOREGROUND)),
                fixture.engine.calls,
            )
        }
    }

    @Test
    fun differentRegisteredVersionIsInstalledAgain() {
        val fixture = Fixture(record = hostRecord().copy(versionCode = 5L))
        fixture.engine.currentStatus = registered(versionCode = 4L)

        assertEquals(LaunchResult.Accepted(guestId), fixture.route())
        assertEquals(hostLaunchCalls(guestId, OpenMode.MANUAL_FOREGROUND), fixture.engine.calls)
    }

    @Test
    fun fileSourcesPreserveBaseAndSplitOrder() {
        val splits = listOf("/apks/split-language.apk", "/apks/split-abi.apk")
        for (source in listOf(BootstrapSource.OFFICIAL_DOWNLOAD, BootstrapSource.PREINSTALLED_PACKAGE)) {
            val fixture = Fixture(
                record = hostRecord().copy(source = source, baseApkPath = basePath, splitApkPaths = splits),
                files = setOf(basePath) + splits,
            )

            assertEquals(LaunchResult.Accepted(guestId), fixture.route())
            assertEquals(
                listOf(
                    StatusCall(guestId),
                    InstallRequest.ImportedFiles(guestId, listOf(basePath) + splits),
                    OpenCall(guestId, OpenMode.MANUAL_FOREGROUND),
                ),
                fixture.engine.calls,
            )
        }
    }

    @Test
    fun missingOrUnmaterializedBaseApkStopsBeforeEngine() {
        for (path in listOf(null, "", "assets://preinstalled/base.apk", "/apks/missing.apk")) {
            val fixture = Fixture(
                record = hostRecord().copy(source = BootstrapSource.PREINSTALLED_PACKAGE, baseApkPath = path),
                files = setOf("assets://preinstalled/base.apk"),
            )

            fixture.assertSourceUnavailable()
        }
    }

    @Test
    fun absentHostPackageNameStopsBeforeEngine() {
        for (packageName in listOf(null, "", "  ")) {
            Fixture(record = hostRecord().copy(packageName = packageName)).assertSourceUnavailable()
        }
    }

    @Test
    fun installRejectedOrNeedsUserKeepsCodeAndMessageWithoutOpening() {
        val cases = listOf(
            InstallResult.Rejected(InstallErrorCode.SIGNING_MISMATCH, "签名不匹配") to
                LaunchResult.Failed(guestId, "SIGNING_MISMATCH", "签名不匹配"),
            InstallResult.NeedsUser(InstallErrorCode.SOURCE_UNAVAILABLE, "需要选择安装文件") to
                LaunchResult.Failed(guestId, "SOURCE_UNAVAILABLE", "需要选择安装文件"),
        )
        for ((engineResult, expectedResult) in cases) {
            val fixture = Fixture()
            fixture.engine.installBehavior = { engineResult }

            val result = fixture.route()
            if (expectedResult.code == "SOURCE_UNAVAILABLE") {
                assertTrue(result is LaunchResult.Failed)
                val failure = result as LaunchResult.Failed
                assertEquals(guestId, failure.appId)
                assertEquals(expectedResult.code, failure.code)
                for (field in listOf(
                    "Example", "来源 HOST_REFERENCE", "包名=$hostPackage", "APK 路径=", "期望",
                    "实际引擎错误：${expectedResult.message}", "请恢复该来源文件或点重试重新下载",
                )) {
                    assertTrue("缺少诊断字段 $field", failure.message.contains(field))
                }
            } else {
                assertEquals(expectedResult, result)
            }
            assertEquals(
                listOf(StatusCall(guestId), InstallRequest.HostReference(hostPackage, guestId)),
                fixture.engine.calls,
            )
        }
    }

    @Test
    fun failedAgentOpenPreservesErrorWithoutFallingBack() {
        val fixture = Fixture()
        fixture.engine.openBehavior = { OpenResult.Failed(it, InstallErrorCode.ENGINE_UNAVAILABLE, "内核不可用") }

        assertEquals(
            LaunchResult.Failed(guestId, "ENGINE_UNAVAILABLE", "内核不可用"),
            fixture.route(origin = LaunchOrigin.AGENT_OFFSCREEN),
        )
        assertEquals(hostLaunchCalls(guestId, OpenMode.AGENT_OFFSCREEN), fixture.engine.calls)
    }

    @Test
    fun manualInstallAndOpenFailuresKeepEngineErrorsAndNeverReportSuccess() {
        for (code in listOf(InstallErrorCode.ENGINE_UNAVAILABLE, InstallErrorCode.UNSUPPORTED_MODE)) {
            val raw = "No guest kernel is configured\n" + "full details ".repeat(400)
            val expected = LaunchResult.Failed(guestId, code.name, engineErrorMessage(code.name, raw))
            val registration = Fixture()
            registration.engine.installBehavior = { InstallResult.Rejected(code, raw) }
            assertEquals(expected, registration.route())
            assertEquals(hostLaunchCalls(guestId, OpenMode.MANUAL_FOREGROUND).dropLast(1), registration.engine.calls)

            val opening = Fixture()
            opening.engine.openBehavior = { OpenResult.Failed(it, code, raw) }
            assertEquals(expected, opening.route())
            assertEquals(hostLaunchCalls(guestId, OpenMode.MANUAL_FOREGROUND), opening.engine.calls)
        }
    }

    @Test
    fun builtInArchivesReportGuestFailureWithFullDesktopDiagnostics() {
        for ((app, source) in listOf(
            BuiltInApps.CHROME to BootstrapSource.PREINSTALLED_PACKAGE,
            BuiltInApps.QQ_DOWNLOADER to BootstrapSource.OFFICIAL_DOWNLOAD,
        )) {
            val path = "/private/${app.appId.value}/base.apk"
            val record = app.copy(source = source, baseApkPath = path, ready = true)
            val raw = "内核未接通\n" + "engine details ".repeat(400)
            val fixture = Fixture(record = record, files = setOf(path))
            fixture.engine.openBehavior = { OpenResult.Failed(it, InstallErrorCode.ENGINE_UNAVAILABLE, raw) }

            val result = fixture.route(app.appId)
            assertEquals(LaunchResult.Failed(app.appId, "ENGINE_UNAVAILABLE", raw), result)
            assertEquals(listOf(
                StatusCall(app.appId), InstallRequest.ImportedFiles(app.appId, listOf(path)),
                OpenCall(app.appId, OpenMode.MANUAL_FOREGROUND),
            ), fixture.engine.calls)
            val diagnostic = requireNotNull(launchDiagnostic(record, result))
            assertTrue(diagnostic.title.contains(app.displayName))
            assertTrue(diagnostic.title.contains("ENGINE_UNAVAILABLE"))
            for (field in listOf(app.displayName, "ENGINE_UNAVAILABLE", raw, source.name,
                requireNotNull(app.packageName), path, "下一步")) {
                assertTrue(diagnostic.body.contains(field))
            }
        }
    }

    @Test
    fun agentEngineUnavailableKeepsOriginalEnglishMessage() {
        val fixture = Fixture()
        fixture.engine.openBehavior = { OpenResult.Failed(it, InstallErrorCode.ENGINE_UNAVAILABLE, "No guest kernel is configured") }
        assertEquals(LaunchResult.Failed(guestId, "ENGINE_UNAVAILABLE",
            "容器 guest 内核尚未接通，当前无法在容器内打开应用。原始错误码 ENGINE_UNAVAILABLE，原始消息：No guest kernel is configured"),
            fixture.route(origin = LaunchOrigin.AGENT_OFFSCREEN))
        assertEquals(hostLaunchCalls(guestId, OpenMode.AGENT_OFFSCREEN), fixture.engine.calls)
    }

    @Test
    fun openNeedsUserPreservesErrorWithoutRetrying() {
        val fixture = Fixture()
        fixture.engine.openBehavior = { OpenResult.NeedsUser(it, InstallErrorCode.UNSUPPORTED_MODE, "需要用户操作") }

        assertEquals(LaunchResult.Failed(guestId, "UNSUPPORTED_MODE", "需要用户操作"), fixture.route())
        assertEquals(hostLaunchCalls(guestId, OpenMode.MANUAL_FOREGROUND), fixture.engine.calls)
    }

    @Test
    fun engineExceptionReportsLaunchExceptionWithoutRetrying() {
        val fixture = Fixture()
        fixture.engine.openBehavior = { throw IllegalStateException("引擎抛出异常") }

        assertEquals(LaunchResult.Failed(guestId, "LAUNCH_EXCEPTION", "引擎抛出异常"), fixture.route())
        assertEquals(hostLaunchCalls(guestId, OpenMode.MANUAL_FOREGROUND), fixture.engine.calls)
    }

    @Test
    fun injectedQueriesReportLaunchExceptionBeforeCallingEngine() {
        val record = hostRecord().copy(source = BootstrapSource.OFFICIAL_DOWNLOAD, baseApkPath = basePath)
        val engine = FakeEngine()
        val routers = listOf(
            AndroidDesktopEntryRouter({ error("目录读取失败") }, { null }, engine, { true }) to "目录读取失败",
            AndroidDesktopEntryRouter({ record }, { throw IllegalStateException() }, engine, { true }) to
                "java.lang.IllegalStateException",
            AndroidDesktopEntryRouter({ record }, { null }, engine, { error("文件查询失败") }) to "文件查询失败",
        )

        for ((router, message) in routers) {
            assertEquals(
                LaunchResult.Failed(guestId, "LAUNCH_EXCEPTION", message),
                router.route(LaunchRequest(guestId, LaunchOrigin.MANUAL_DESKTOP)),
            )
        }
        assertTrue(engine.calls.isEmpty())
    }

    private class Fixture(
        record: CatalogRecord = hostRecord(),
        state: BootstrapState? = null,
        files: Set<String> = emptySet(),
        localRuntime: LocalRuntimeGateway = LocalRuntimeGateway { error("意外打开本地窗口") },
    ) {
        val engine = FakeEngine()
        private val router = AndroidDesktopEntryRouter(
            findRecord = { appId -> record.takeIf { it.appId == appId } },
            findState = { appId -> state?.takeIf { it.appId == appId } },
            engine = engine,
            isFile = files::contains,
            localRuntime = localRuntime,
        )

        fun route(appId: AppId = guestId, origin: LaunchOrigin = LaunchOrigin.MANUAL_DESKTOP) =
            if (origin == LaunchOrigin.AGENT_OFFSCREEN) router.openAgent(appId, 42, 3)
            else router.route(LaunchRequest(appId, origin))

        fun assertNotReady(expectedPhase: String, expectedError: String? = null) {
            val result = route()
            assertTrue(result is LaunchResult.NotReady)
            assertEquals(guestId, result.appId)
            val reason = (result as LaunchResult.NotReady).reason
            assertTrue(reason.contains(expectedPhase))
            if (expectedError != null) assertTrue(reason.contains(expectedError))
            assertTrue(engine.calls.isEmpty())
        }

        fun assertSourceUnavailable() {
            val result = route()
            assertTrue(result is LaunchResult.Failed)
            val failure = result as LaunchResult.Failed
            assertEquals("SOURCE_UNAVAILABLE", failure.code)
            assertEquals(guestId, failure.appId)
            assertTrue(failure.message.isNotBlank())
            assertTrue(engine.calls.isEmpty())
        }
    }

    private data class StatusCall(val appId: AppId)
    private data class OpenCall(val appId: AppId, val mode: OpenMode)

    private class FakeEngine : LaunchEngineGateway {
        val calls = mutableListOf<Any>()
        var currentStatus: EngineStatus = EngineStatus.NotRegistered
        var installBehavior: (InstallRequest) -> InstallResult = {
            InstallResult.Installed(installed(it.appId))
        }
        var openBehavior: (AppId) -> OpenResult = { OpenResult.Accepted(it, 1L) }

        override fun status(appId: AppId): EngineStatus {
            calls.add(StatusCall(appId))
            return currentStatus
        }

        override fun install(request: InstallRequest): InstallResult {
            calls.add(request)
            return installBehavior(request)
        }

        override fun open(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult {
            assertEquals(if (mode == OpenMode.AGENT_OFFSCREEN) DisplayLease(appId, 1, 42, 3) else null, displayLease)
            calls.add(OpenCall(appId, mode))
            return openBehavior(appId)
        }
    }

    private companion object {
        val guestId = AppId("guest.example")
        val appIds = listOf(AppId("builtin.dsh"), AppId("browser.chrome"), AppId("market.qqdownloader"), guestId)
        const val hostPackage = "dev.example.guest"
        const val basePath = "/apks/base.apk"

        fun hostRecord(appId: AppId = guestId) = CatalogRecord(
            appId = appId,
            displayName = "Example",
            iconSource = IconSource.Placeholder,
            sortOrder = 0,
            source = BootstrapSource.HOST_REFERENCE,
            packageName = hostPackage,
            ready = true,
        )

        fun hostLaunchCalls(appId: AppId, mode: OpenMode): List<Any> =
            listOf(StatusCall(appId), InstallRequest.HostReference(hostPackage, appId), OpenCall(appId, mode))

        fun registered(versionCode: Long) =
            EngineStatus.Registered(RegistryEntry(installed(guestId, versionCode), RegistryState.AVAILABLE))

        fun installed(appId: AppId, versionCode: Long = 5L) = InstalledPackage(
            appId = appId,
            identity = PackageIdentity(hostPackage, versionCode, null, setOf("a".repeat(64))),
            base = ApkArtifact(ApkRole.BASE, null, basePath, 1L),
            splits = emptyList(),
            source = PackageSource.HOST_REFERENCE,
            generation = 1L,
            installedAtEpochMs = 0L,
            dataSpaceId = "test-data",
        )
    }
}
