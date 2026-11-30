// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors
package io.a10vm.runtime

import io.a10vm.records.RecordCollector
import io.a10vm.records.RecordFilter
import io.a10vm.records.RecordKind
import io.a10vm.records.RecordStatus
import io.a10vm.records.RecordStore
import io.a10vm.ui.settings.AppPreferences
import io.a10vm.ui.settings.SettingsBackup
import io.a10vm.ui.vm.vmRuntimeDuration
import kotlinx.coroutines.runBlocking
import me.kanadex.geometryos.shared.VmListOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/*
 * 运行统计只依赖注册表：记录归档被清掉之后，创建与启动时间仍然可读。
 *
 * 说明：本类历史上还承载了「列表排序设置导出/恢复」与「运行时长时间格式化」
 * 两组与注册表无关的用例。为兼容既有 CI 的 --tests 过滤与 IDE 运行配置，
 * 暂不拆分；若后续拆分，请同步更新调用方（见下方可选方案）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VmStatsRegistryTest {
    @Test fun nonDefaultSortSurvivesSettingsExportAndRestore() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = AppPreferences.get(context)
        val original = prefs.vmListOrder.value
        val custom = VmListOrder(
            VmListOrder.Field.Name,
            VmListOrder.Direction.Ascending,
        )
        try {
            prefs.setVmListOrder(custom)
            val preview = SettingsBackup.parse(SettingsBackup.exportPayload(context, "test", 1L))
            prefs.setVmListOrder(VmListOrder())
            SettingsBackup.apply(context, preview)
            prefs.reload()
            assertEquals(custom, prefs.vmListOrder.value)
        } finally {
            prefs.setVmListOrder(original)
        }
    }

    @Test fun formatsRunningCompletedAndInterruptedSessions() {
        val start = 1_700_000_000_000L
        val duration = ::vmRuntimeDuration
        assertEquals("已结束且时长 0", "0 秒", duration(start, start, false, start))
        assertEquals("已结束 65 秒", "1 分 5 秒", duration(start, start + 65_000, false, start + 100_000))
        assertEquals("运行中按 now 计时", "1 小时 1 分 1 秒（运行中）", duration(start, 0, true, start + 3_661_000))
        assertEquals("未结束且非运行中", "未知", duration(start, 0, false, start + 3_661_000))
    }

    @Test fun statsSurviveRecordCleanup() {
        val context = RuntimeEnvironment.getApplication()
        val registry = VmRegistry.get(context)
        val device = registry.create("android15@1.0.0", "", "Builtin", "Android 15")
        assertTrue("createdAt 应被写入", device.createdAt > 0L)
        assertEquals("新设备 bootAt 应为 0", 0L, device.bootAt)

        val started = 1_700_000_000_000L
        assertTrue("markSessionStarted 应返回 true", registry.markSessionStarted(device.id, started))
        val running = checkNotNull(registry.find(device.id))
        assertEquals(started, running.bootAt)
        assertEquals(started, running.sessionStartedAt)
        assertEquals(0L, running.sessionEndedAt)

        val ended = started + 65_000L
        assertTrue("markSessionEnded 应返回 true", registry.markSessionEnded(device.id, ended))
        // 重复收尾不覆盖第一次结束时间
        registry.markSessionEnded(device.id, ended + 1_000L)
        val finished = checkNotNull(registry.find(device.id))
        assertEquals(ended, finished.sessionEndedAt)
        assertEquals(65_000L, finished.sessionEndedAt - finished.sessionStartedAt)

        RecordCollector.recordMeta(
            context, device.id, device.name, device.romId, null, 35,
            RecordKind.LAUNCH, RecordStatus.SUCCESS, "fixture launch",
        )
        runBlocking { RecordCollector.awaitOperationArchives(device.id) }
        val store = RecordStore.get(context)
        val records = store.query(RecordFilter(vmId = device.id))
        assertTrue("应至少产生一条记录", records.isNotEmpty())
        RecordCollector.deleteArchives(context, records)
        store.delete(records.map { it.id })
        assertTrue("清理后记录应为空", store.query(RecordFilter(vmId = device.id)).isEmpty())
        val afterCleanup = checkNotNull(registry.find(device.id))
        assertEquals(device.createdAt, afterCleanup.createdAt)
        assertEquals(started, afterCleanup.bootAt)
        assertEquals(ended, afterCleanup.sessionEndedAt)
    }
}
