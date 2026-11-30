// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors
package me.kanadex.geometryos.rom

import android.content.Context
import android.net.Uri
import io.a10vm.records.RecordArchive
import io.a10vm.records.RecordCollector
import io.a10vm.records.RecordFilter
import io.a10vm.records.RecordKind
import io.a10vm.records.RecordStatus
import io.a10vm.records.RecordStore
import io.a10vm.runtime.VmRegistry
import io.a10vm.runtime.VmRomResolutionCache
import io.a10vm.runtime.romBinding
import io.a10vm.ui.verse.AppState
import io.a10vm.ui.vm.CreateVmAction
import io.a10vm.ui.vm.CreateVmViewModel
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.kanadex.geometryos.backup.BackupAction
import me.kanadex.geometryos.backup.BackupArchive
import me.kanadex.geometryos.backup.BackupClient
import me.kanadex.geometryos.backup.BackupLibrary
import me.kanadex.geometryos.backup.BackupRestore
import me.kanadex.geometryos.backup.BackupRomSelection
import me.kanadex.geometryos.backup.BackupViewModel
import me.kanadex.geometryos.backup.BackupVmSettings
import me.kanadex.geometryos.boot.BootGateSequence
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

/**
 * 覆盖 ROM 仓储与备份/创建 VM 的端到端工作流：
 *  - 导入 ROM → 校验可再取回的 zip → 创建 VM → 通过 [RomRepository.ensureUsable]
 *    在文件缺失与整目录缺失两种情况下自动修复/重新解包，并生成对应 operation 记录；
 *  - 同一 [RomRef.key] 下不同 payload 的版本判定与解析缓存行为；
 *  - 备份详情页展示实测 ROM 体积；
 *  - ROM 管理列表预选到精确 row、并仅在用户确认后才创建 VM；
 *  - 备份恢复内嵌 ROM 时，即便 ROM 已安装也走 import 去重路径。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomRepositoryWorkflowTest {
    @Test
    fun importsListsRepairsAndReextractsUsingIsolatedData() {
        val context = RuntimeEnvironment.getApplication() as Context
        context.registerStats()
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "rom-workflow-").toFile()
        val payloadFile = File(work, "payload/rootfs/system/build.prop")
        payloadFile.parentFile!!.mkdirs()
        payloadFile.writeText("ro.build.version.release=15\n", Charsets.UTF_8)
        val payloadRoot = File(work, "payload")
        val payloadSha = RomHash.payloadSha256(payloadRoot).first
        val inputsText = JSONObject()
            .put("guestSdk", 35)
            .put("data", JSONArray().put(JSONObject()
                .put("name", "payload/rootfs/system/build.prop")
                .put("bytes", payloadFile.length())
                .put("sha256", RomHash.fileSha256(payloadFile))))
            .put("files", JSONArray())
            .toString()
        val propertiesText = listOf(
            "schema: versebox-rom/2",
            "id: android15",
            "romVersion: 9.8.7",
            "name: Android 15 Fixture",
            "androidVersion: 15",
            "apiLevel: 35",
            "description: Repository fixture",
            "inputs: versebox_inputs.json",
            "payloadRoot: payload/",
            "payloadBytes: " + payloadFile.length(),
            "payloadSha256: " + payloadSha,
            "libMode: rom",
            "packedBy: app-unit-test",
            "packedAt: test",
        ).joinToString("\n")
        val sourceZip = File(work, "android15-9.8.7.zip")
        ZipOutputStream(sourceZip.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(RomLayout.PROPERTIES))
            zip.write(propertiesText.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(RomLayout.INPUTS))
            zip.write(inputsText.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("payload/"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("payload/rootfs/system/build.prop"))
            zip.write(payloadFile.readBytes())
            zip.closeEntry()
        }
        val uri = Uri.fromFile(sourceZip)
        val repository = RomRepository.get(context)
        val imported = repository.importFromUri(uri) {}
        assertFalse("首次导入不应被判为重复", imported.duplicate)
        runBlocking { RecordCollector.awaitOperationArchives("rom") }
        val backupRom = File(work, "backup-rom.zip")
        repository.openBackupArchive(
            RomRef(imported.row.key, imported.row.source, imported.row.payloadSha256),
        ).use { input ->
            backupRom.outputStream().use(input::copyTo)
        }
        assertEquals("备份副本应保留相同 zip 长度", sourceZip.length(), backupRom.length())
        assertEquals("备份副本应保留相同 payload 摘要", payloadSha, RomPackage.read(backupRom).payloadSha256)

        val device = VmRegistry.get(context).create(
            imported.row.key, payloadSha, RomSource.Imported.name,
        )
        val rows = repository.rows()
        val row = rows.single { it.rowId == imported.row.rowId }
        assertEquals("archiveBytes 应等于源 zip 长度", sourceZip.length(), row.archiveBytes)
        assertTrue("解包后占用应大于 0", row.extractedBytes > 0L)
        assertEquals("应只有 1 台 VM 使用该 ROM", 1, row.usedByVms)
        assertEquals(
            RomTexts.bytes(row.archiveBytes) + " / 已解包 " +
                RomTexts.bytes(row.extractedBytes) + " / 1 台虚拟机使用",
            RomTexts.meta(row),
        )
        assertTrue("新建 VM id 不应为空", device.id.isNotBlank())
        assertEquals("全部 row 的 usedByVms 合计应为 1", 1, rows.sumOf { it.usedByVms })

        val layout = RomStorage.layout(context)
        val romDir = layout.dirFor(imported.row.key, payloadSha)
        val missing = File(romDir, "payload/rootfs/system/build.prop")
        missing.delete()
        repository.ensureUsable(imported.row.key, payloadSha, {})
        assertTrue("单文件缺失时应被重新解包", missing.isFile)
        runBlocking { RecordCollector.awaitOperationArchives("rom") }
        romDir.deleteRecursively()
        repository.ensureUsable(imported.row.key, payloadSha, {})
        assertTrue("整目录缺失时应被重新解包", missing.isFile)
        runBlocking { RecordCollector.awaitOperationArchives("rom") }

        RecordCollector.recordMeta(
            context = context,
            vmId = "rom",
            vmName = "ROM 管理",
            romId = imported.row.key,
            romName = imported.row.displayName,
            apiLevel = imported.row.apiLevel,
            kind = RecordKind.ROM_CHECK,
            status = RecordStatus.FAILED,
            detail = "CI异常堆栈夹具",
            failure = IllegalStateException("fixture failure"),
        )
        runBlocking { RecordCollector.awaitOperationArchives("rom") }
        val records = RecordStore.get(context).query(RecordFilter(vmId = "rom"))
        val importedRecord = records.single { it.kind == RecordKind.ROM_IMPORT }
        val repair = records.single { it.kind == RecordKind.ROM_REPAIR }
        val reextract = records.single { it.kind == RecordKind.ROM_REEXTRACT }
        assertTrue("repair 时间应不晚于 reextract", repair.startedAt <= reextract.startedAt)
        assertNotNull("导入记录应写入 logDir", importedRecord.logDir)
        assertTrue(
            "repair 记录应包含 operation.log",
            RecordArchive.entries(context, repair).any { it.path == "operation.log" },
        )
        val failed = records.single { it.kind == RecordKind.ROM_CHECK }
        assertTrue(
            "失败记录 operation.log 应包含 stackTrace",
            RecordArchive.readText(context, failed, "operation.log").contains("stackTrace"),
        )

        val second = repository.importFromUri(
            Uri.fromFile(createRomFixture(work, "different same-version payload")),
        ) {}
        assertEquals("同版本不同 payload 应共享 rom key", imported.row.key, second.row.key)
        assertNotEquals("同版本不同 payload 的摘要应不同", imported.row.payloadSha256, second.row.payloadSha256)
        assertTrue(VmRegistry.get(context).setRomId(
            device.id, second.row.key, second.row.payloadSha256, second.row.source.name,
        ))
        repository.delete(second.row.rowId)

        val selected = RomRef(second.row.key, second.row.source, second.row.payloadSha256)
        val decision = RomVersionPolicy.decision(repository.versionEntries()[second.row.id].orEmpty(), selected)
        assertTrue("删除后版本决策应为 CurrentMissing", decision is RomVersionDecision.CurrentMissing)
        assertNull("被删除的 payload 不应再被解析", repository.resolve(second.row.key, second.row.payloadSha256))
        assertNotNull("原始 payload 仍应可解析", repository.resolve(imported.row.key, payloadSha))
        assertFalse("archive 应已随 row 删除", repository.hasArchive(second.row.key, second.row.payloadSha256))

        val registry = VmRegistry.get(context)
        val cache = VmRomResolutionCache()
        val revision = repository.revision.value
        fun resolve() = cache.resolve(
            checkNotNull(registry.find(device.id)).romBinding(),
            repository.revision.value,
        ) {
            repository.resolve(it.key, it.payload)
        }
        assertNull("切回已删除 payload 后解析应为 null", resolve())
        assertTrue(registry.setRomId(device.id, imported.row.key, payloadSha, imported.row.source.name))
        assertEquals("setRomId 不应触发 revision 变更", revision, repository.revision.value)
        assertEquals(
            "切回后应解析到原 romDir",
            romDir.canonicalFile,
            resolve()?.romRoot?.canonicalFile,
        )
    }

    @Test
    fun backupDetailReportsMeasuredRomSize() {
        val context = RuntimeEnvironment.getApplication()
        context.registerStats()
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "rom-size-").toFile()
        val archive = createRomFixture(work, "measured size fixture")
        val properties = RomPackage.read(archive)
        val registry = VmRegistry.get(context)
        val device = registry.create(properties.key, properties.payloadSha256, RomSource.Imported.name)
        val root = registry.rootOf(device)
        root.resolve("vm/rootfs/data/local/sentinel").apply {
            checkNotNull(parentFile).mkdirs()
            writeText("keep")
        }
        val settings = BackupVmSettings(
            device.name, "", BackupRomSelection(
                properties.id, properties.romVersion, properties.payloadSha256,
                RomSource.Imported.name, properties.name,
            ),
        )
        val staged = work.resolve("size.zip")
        val manifest = BackupArchive.write(
            staged, root, settings, BackupClient(context.packageName, "test", 1), archive,
        )
        val library = BackupLibrary.get(context)
        val id = library.publish(staged, manifest)
        val embedded = library.readEmbeddedRom(id) {}
        assertEquals("详情页显示的 ROM 体积应等于源 zip 大小", archive.length(), embedded.bytes)
        assertEquals("内嵌 ROM 摘要 key 应一致", properties.key, embedded.properties.key)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val backup = BackupViewModel(context, AppState(context), scope)
            backup.dispatch(BackupAction.ShowDetail(id))
            runBlocking {
                withTimeout(15_000) {
                    val detail = backup.state.first { !it.isLoadingDetail && it.detail != null }
                    assertEquals("详情页展示的 ROM 字节数不符", archive.length(), detail.detailRomBytes)
                    assertTrue(
                        "详情页标题应包含 romVersion，实际为：${detail.detailRomTitle}",
                        checkNotNull(detail.detailRomTitle).contains(properties.romVersion),
                    )
                    assertTrue("详情页日期不应为空", detail.detailDate.isNotBlank())
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun romManagementPreselectsExactRowAndCreatesOnlyAfterConfirmation() {
        val context = RuntimeEnvironment.getApplication()
        context.registerStats()
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "create-from-rom-").toFile()
        val repository = RomRepository.get(context)
        val row = repository.importFromUri(Uri.fromFile(createRomFixture(work, "create fixture"))) {}.row
        val registry = VmRegistry.get(context)
        val name = row.displayName + " 虚拟机"
        val source = registry.create(row.key, row.payloadSha256, row.source.name, row.displayName)
        assertEquals("按 ROM 直接创建的 VM 名应与 row.displayName+虚拟机 一致", name, source.name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val app = AppState(context)
            val backup = BackupViewModel(context, app, scope)
            val roms = RomListViewModel(context, app, scope, RomListMode.Manage)
            runBlocking {
                withTimeout(15_000) {
                    roms.state.first { state -> state.rows.any { it.rowId == row.rowId } }
                    roms.dispatch(RomListAction.Create(row.rowId))
                    val route = checkNotNull(roms.state.first { it.createRoute != null }.createRoute)
                    assertEquals("ROM 管理进入创建表单应预选精确 row", row.rowId, route.romRowId)
                    val form = CreateVmViewModel(app, scope, backup, route)
                    form.state.first { it.rowId == row.rowId }
                    assertEquals("进入创建表单时不应改变已有 VM 列表", listOf(source), registry.list())
                    form.dispatch(CreateVmAction.SetName(name))
                    form.dispatch(CreateVmAction.Create)
                    val result = form.state.first { it.createdId != null || it.error != null }
                    val created = checkNotNull(registry.find(result.createdId)) { result.error.orEmpty() }
                    // 注意：显示名在去重拼接 "(1)" 时会被截断到约 21 个字符，
                    // 因此期望值为 "Fixtur"（少一个 e）。改动此断言前请先确认
                    // VmRegistry 的名称去重与显示名长度上限策略。
                    assertEquals("Android 15 Fixtur 虚拟机(1)", created.name)
                    assertEquals("ROM id 应沿用 row.key", row.key, created.romId)
                    assertEquals("ROM payload 应沿用 row.payloadSha256", row.payloadSha256, created.romPayload)
                    assertEquals("ROM source 应沿用 row.source", row.source.name, created.romSource)
                    RecordCollector.awaitOperationArchives(created.id)
                    val record = RecordStore.get(context)
                        .query(RecordFilter(vmId = created.id))
                        .single { it.kind == RecordKind.CREATE_VM }
                    assertTrue(
                        "创建记录应记录重名纠正信息",
                        RecordArchive.readText(context, record, "operation.log").contains("虚拟机名称重复"),
                    )
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun restoreRoutesEmbeddedRomThroughImportEvenWhenAlreadyInstalled() {
        val context = RuntimeEnvironment.getApplication()
        context.registerStats()
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "backup-rom-workflow-").toFile()
        val archive = createRomFixture(work, "guest boot fixture")
        val properties = RomPackage.read(archive)
        val repository = RomRepository.get(context)
        val registry = VmRegistry.get(context)
        val library = BackupLibrary.get(context)
        val restore = BackupRestore(context)
        val original = registry.create(properties.key, properties.payloadSha256, RomSource.Imported.name)
        val root = registry.rootOf(original)
        val sentinel = "vm/rootfs/data/local/backup-sentinel"
        root.resolve(sentinel).apply {
            checkNotNull(parentFile).mkdirs()
            writeText("original data")
        }
        val settings = BackupVmSettings(
            original.name, "480x800@240", BackupRomSelection(
                properties.id, properties.romVersion, properties.payloadSha256,
                RomSource.Imported.name, properties.name,
            ),
        )
        val staged = work.resolve("backup.zip")
        val manifest = BackupArchive.write(
            staged, root, settings, BackupClient(context.packageName, "test", 1), archive,
        )
        val id = library.publish(staged, manifest)
        assertEquals("发布后 library 只应有一条记录", id, library.rows().single().id)
        assertNull(
            "原始 ROM 尚未导入时不应有 row",
            repository.rowFor(RomRef(properties.key, RomSource.Imported, properties.payloadSha256)),
        )
        val vmIds = mutableSetOf(original.id)
        repeat(2) { index ->
            val prepared = restore.prepare(id, {}, {})
            val outcome = repository.importFromUri(checkNotNull(prepared.romUri)) {}
            assertEquals("第二次恢复应被判为 duplicate", index == 1, outcome.duplicate)
            val instance = restore.commit(prepared, "备份恢复 " + (index + 1), outcome)
            assertTrue("恢复出的 VM id 应唯一：${instance.id}", vmIds.add(instance.id))
            assertEquals(settings.displayMode, instance.displayMode)
            assertEquals(properties.payloadSha256, instance.romPayload)
            assertEquals("original data", registry.rootOf(instance).resolve(sentinel).readText())
            if (index == 1) runBlocking {
                val binding = RomRef(instance.romId, outcome.row.source, instance.romPayload)
                val extracted = repository.specOf(outcome.row).romRoot!!
                assertTrue(extracted.resolve("payload/rootfs/system/build.prop").delete())
                val sequence = BootGateSequence(context.resources)
                suspend fun gate() = sequence.run(
                    binding = { binding },
                    entries = { repository.versionEntries()[properties.id].orEmpty() },
                    inspect = { ref -> repository.rowFor(ref)?.let { row ->
                        BootGateSequence.Inspection(repository.gate(row), row.key, row.rowId)
                    } },
                    ask = { false },
                )
                assertEquals(
                    "缺失文件应触发 Repair",
                    BootGateSequence.Result.Repair(outcome.row.key, outcome.row.rowId),
                    gate(),
                )
                repository.ensureUsable(outcome.row.key, outcome.row.payloadSha256, {})
                assertEquals("修复后应允许 Start", BootGateSequence.Result.Start, gate())
                assertEquals("original data", registry.rootOf(instance).resolve(sentinel).readText())
            }
        }
        assertEquals("原始根目录哨兵不应被恢复流程修改", "original data", root.resolve(sentinel).readText())
        runBlocking { RecordCollector.awaitOperationArchives("rom") }
    }

    /**
     * 在 `work` 下生成一份满足 [RomLayout] 的最小 ROM zip，payload 内仅含
     * `rootfs/system/build.prop`（内容为 [payloadText]）。
     */
    private fun createRomFixture(work: File, payloadText: String): File {
        val payload = File(work, "payload-" + payloadText.hashCode() + "/rootfs/system/build.prop")
        payload.parentFile!!.mkdirs()
        payload.writeText(payloadText, Charsets.UTF_8)
        val payloadRoot = payload.parentFile!!.parentFile!!.parentFile!!
        val sha = RomHash.payloadSha256(payloadRoot).first
        val inputs = JSONObject()
            .put("guestSdk", 35)
            .put("data", JSONArray().put(JSONObject()
                .put("name", "payload/rootfs/system/build.prop")
                .put("bytes", payload.length())
                .put("sha256", RomHash.fileSha256(payload))))
            .put("files", JSONArray())
            .toString()
        val properties = listOf(
            "schema: versebox-rom/2", "id: android15", "romVersion: 9.8.7",
            "name: Android 15 Fixture", "androidVersion: 15", "apiLevel: 35",
            "description: Repository fixture", "inputs: versebox_inputs.json", "payloadRoot: payload/",
            "payloadBytes: " + payload.length(), "payloadSha256: " + sha, "libMode: rom",
            "packedBy: app-unit-test", "packedAt: test",
        ).joinToString("\n")
        val zipFile = File(work, "fixture-" + payloadText.hashCode() + ".zip")
        ZipOutputStream(zipFile.outputStream()).use { zip ->
            val entries = linkedMapOf(
                RomLayout.PROPERTIES to properties.toByteArray(Charsets.UTF_8),
                RomLayout.INPUTS to inputs.toByteArray(Charsets.UTF_8),
                "payload/" to ByteArray(0),
                "payload/rootfs/system/build.prop" to payload.readBytes(),
            )
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return zipFile
    }

    /**
     * 以宽松的容量参数给 [ShadowStatFs] 注册 fake stats，避免测试在真实磁盘容量下
     * 触发"空间不足"分支。4 个测试用相同参数，仅在测试开头调用一次。
     */
    private fun Context.registerStats() = ShadowStatFs.registerStats(
        filesDir, 1_000_000, 1_000_000, 1_000_000,
    )
}
