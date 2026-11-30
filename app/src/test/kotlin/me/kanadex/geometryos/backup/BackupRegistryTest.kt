// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors
package me.kanadex.geometryos.backup

import android.net.Uri
import io.a10vm.runtime.RenameResult
import io.a10vm.runtime.VmRegistry
import io.a10vm.ui.verse.AppState
import io.a10vm.ui.vm.CreateVmAction
import io.a10vm.ui.vm.CreateVmViewModel
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.kanadex.geometryos.shared.BackupDateGrouping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/*
 * This fixture exercises the real registry and archive against Robolectric's private files.
 * It keeps the source instance registered throughout both restores.
 *
 * 说明：本类还承载了 `BackupState.progressText` 的 UI 格式化用例
 * （progressTextShowsByteProgressWhileWritingRom）。为兼容既有 CI 的 --tests
 * 过滤与 IDE 运行配置，本轮暂不拆分；如后续拆分请同步更新调用方。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupRegistryTest {
    @Test fun progressTextShowsByteProgressWhileWritingRom() {
        val state = BackupState(progress = BackupArchive.Progress(BackupArchive.Phase.WriteRom, 0, 1, 1024, 4096))
        val text = state.progressText
        assertTrue("progressText 应以 '正在写入 ROM 原包' 开头，实际为：$text",
            text.startsWith("正在写入 ROM 原包"))
        assertTrue("progressText 应包含 '/', 实际为：$text", text.contains("/"))
        assertTrue("progressText 应包含 'KB', 实际为：$text", text.contains("KB"))
    }

    @Test fun backupManagementGroupsArchivesAndConfirmsThroughCreationForm() {
        val context = RuntimeEnvironment.getApplication()
        val registry = VmRegistry.get(context)
        val rom = BackupRomSelection("android10", "1.0.1", "b".repeat(64), "Imported", "Android 10")
        val original = registry.create(rom.key, rom.payloadSha256, rom.source, rom.name)
        val root = registry.rootOf(original)
        val settings = BackupVmSettings(original.name, "480x800@240", rom)
        val client = BackupClient(context.packageName, "fixture", 1)
        val work = Files.createTempDirectory(context.filesDir.toPath(), "backup-list-").toFile()
        val library = BackupLibrary.get(context)
        val dated = work.resolve("dated.zip")
        val manifest = BackupArchive.write(dated, root, settings, client, null)
        library.publish(dated, manifest)
        val old = work.resolve("undated.zip")
        val seed = work.resolve("seed.zip")
        BackupArchive.write(seed, root, settings, client, null)
        // 手工重打包 seed -> old，去掉 backup.yaml 里的 createdAtMillis 行，模拟 legacy 归档。
        seed.rewriteWithoutCreatedAt(old)
        val legacy = library.import(Uri.fromFile(old), {}, {})
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val appState = AppState(context)
            val backup = BackupViewModel(context, appState, scope)
            runBlocking {
                withTimeout(10_000) {
                    val list = backup.state.first { !it.isLoading }
                    assertEquals(
                        "列表分组顺序/集合不符",
                        listOf(BackupDateGrouping.Group.TODAY, BackupDateGrouping.Group.UNKNOWN),
                        list.groups.map { it.first },
                    )
                    assertEquals(
                        "legacy 归档摘要文本不符",
                        "Android 10(未知/android10)",
                        list.summaries[legacy],
                    )
                    assertTrue(
                        "dated 归档摘要应以 '/android10)' 结尾，实际为：${list.summaries[manifest.id]}",
                        checkNotNull(list.summaries[manifest.id]).endsWith("/android10)"),
                    )
                    val route = checkNotNull(backup.createRoute(legacy))
                    val form = CreateVmViewModel(appState, scope, backup, route)
                    form.state.first { it.backupSummary == original.name }
                    assertEquals("创建流程不应影响已有 VM 列表", listOf(original), registry.list())
                    form.dispatch(CreateVmAction.SetName(original.name))
                    form.dispatch(CreateVmAction.Create)
                    val result = backup.state.first { it.createdVmId != null || it.error != null }
                    val restored = checkNotNull(registry.find(result.createdVmId)) { result.error.orEmpty() }
                    assertEquals("同 VM 重名应追加 (1) 后缀", original.name + "(1)", restored.name)
                    assertEquals(rom.key, restored.romId)
                    assertEquals(settings.displayMode, restored.displayMode)
                    assertNotEquals("恢复出的 VM 目录应与原始实例不同", original.root, restored.root)
                    val rename = registry.rename(restored.id, original.name)
                    val renamed = rename as RenameResult.Renamed
                    assertEquals("重命名后设备名应为修改后的名称", restored.name, renamed.device.name)
                    assertTrue(
                        "重命名纠正消息应包含目标名称，实际为：${renamed.correctionMessage}",
                        checkNotNull(renamed.correctionMessage).contains(restored.name),
                    )
                }
            }
        } finally {
            // work 为 Robolectric 私有目录下的临时目录，进程结束即失效；
            // 此处不主动删除，因为 BackupLibrary.publish/import 是否持有内部文件引用
            // 无法从当前代码确认，盲目删除有副作用风险。
            scope.cancel()
        }
    }

    @Test fun restoresSettingsAndDataWithFreshIds() {
        val context = RuntimeEnvironment.getApplication()
        val registry = VmRegistry.get(context)
        val rom = BackupRomSelection("android10", "1.0.1", "b".repeat(64), "Imported", "Android 10")
        val original = registry.create(rom.key, rom.payloadSha256, rom.source)
        assertTrue("setDisplayMode 应返回 true", registry.setDisplayMode(original.id, "480x800@240"))
        val source = checkNotNull(registry.find(original.id))
        val root = registry.rootOf(source)
        val path = "vm/rootfs/data/local/backup-sentinel"
        root.resolve(path).apply { checkNotNull(parentFile).mkdirs(); writeText("guest-data") }
        val work = Files.createTempDirectory(context.filesDir.toPath(), "backup-fixture-").toFile()
        val zip = work.resolve("backup.zip")
        val settings = BackupVmSettings(source.name, source.displayMode, rom)
        BackupArchive.write(zip, root, settings, BackupClient(context.packageName, "fixture", 1), null)

        val conflict = work.resolve("conflict")
        BackupArchive.restoreTree(zip, conflict)
        val events = mutableListOf<String>()
        val corrected = registry.commitRestored(settings, conflict, events::add)
        assertEquals("冲突时应追加 (1) 后缀", source.name + "(1)", corrected.name)
        assertTrue(
            "纠正消息应包含新名字，实际为：${events.singleOrNull()}",
            events.single().contains(corrected.name),
        )
        assertEquals("guest-data", registry.rootOf(corrected).resolve(path).readText())

        val ids = mutableSetOf(source.id)
        repeat(2) { index ->
            val staging = work.resolve("restore-$index")
            val manifest = BackupArchive.restoreTree(zip, staging)
            val restored = registry.commitRestored(manifest.settings.copy(name = "恢复夹具 " + (index + 1)), staging)
            val stored = checkNotNull(registry.find(restored.id))
            assertTrue("恢复出的 VM id 不应与已有 id 冲突：${stored.id}", ids.add(stored.id))
            assertNotEquals("恢复出的 VM 目录应与原始实例不同", source.root, stored.root)
            assertEquals(restored.name, stored.name)
            assertEquals(source.displayMode, stored.displayMode)
            assertEquals(source.romId, stored.romId)
            assertEquals(source.romPayload, stored.romPayload)
            assertEquals(source.romSource, stored.romSource)
            assertEquals("guest-data", registry.rootOf(stored).resolve(path).readText())
        }
        assertEquals("原始 VM 应保持不变", source, registry.find(source.id))
        assertEquals("原始根目录内容不应被恢复流程修改", "guest-data", root.resolve(path).readText())
    }

    /**
     * 将 [this] 的 zip 内容逐条复制到 [target]，且仅对 `backup.yaml` 条目剔除
     * `createdAtMillis:` 行，以模拟"早期版本未写入 createdAtMillis"的 legacy 归档。
     * 其余条目按字节原样复制。
     */
    private fun File.rewriteWithoutCreatedAt(target: File) {
        ZipFile(this).use { input ->
            ZipOutputStream(target.outputStream()).use { output ->
                for (entry in input.entries()) {
                    output.putNextEntry(ZipEntry(entry.name))
                    val bytes = input.getInputStream(entry).use { it.readBytes() }
                    val data = if (entry.name == "backup.yaml") {
                        bytes.decodeToString().lineSequence()
                            .filterNot { it.startsWith("createdAtMillis:") }
                            .joinToString("\n").encodeToByteArray()
                    } else {
                        bytes
                    }
                    output.write(data)
                    output.closeEntry()
                }
            }
        }
    }
}
