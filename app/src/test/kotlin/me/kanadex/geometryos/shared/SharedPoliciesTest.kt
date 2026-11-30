// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors
package me.kanadex.geometryos.shared

import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure policies use fixed inputs so the tests run without a device, filesystem or SQLite.
 * Workflow fixtures exercise those dependencies separately.
 */
class SharedPoliciesTest {
    private val now = Instant.parse("2026-11-28T08:00:00Z").toEpochMilli()
    private val day = TimeUnit.DAYS.toMillis(1)

    /** 所有用例共享的名称长度上限（以 Unicode 码点计，由 VmInstanceNamePolicy 决定）。 */
    private val maxLength = 24

    @Test fun groupsAtEveryBoundaryAndSortsWithinGroups() {
        // 0、1、7、30、183、365 天前各取一个样本，覆盖 BackupDateGrouping 全部边界。
        val ages = listOf(0L, 1L, 7L, 30L, 183L, 365L)
        val times = ages.map { now - it * day }
        // 输入故意打乱：null + 1ms 前 + 由远及近的边界样本；
        // 输出应回到 Group.entries 的声明顺序，且组内按时间倒序排列。
        val sorted = BackupDateGrouping.groupAndSort(listOf(null, now - 1) + times.reversed(), now) { it }
        assertEquals(
            "分组顺序应与 Group.entries 声明顺序一致",
            BackupDateGrouping.Group.entries,
            sorted.map { it.first },
        )
        assertEquals("TODAY 组应按时间倒序含 [now, now-1]", listOf(now, now - 1), sorted.first().second)
        assertEquals("UNKNOWN 组应只含 null", listOf(null), sorted.last().second)
        assertEquals(
            "未来时间应归入 UNKNOWN",
            BackupDateGrouping.Group.UNKNOWN,
            BackupDateGrouping.group(now + 1, now),
        )
        assertEquals(
            "epoch 0（1970-01-01）应归入 UNKNOWN",
            BackupDateGrouping.Group.UNKNOWN,
            BackupDateGrouping.group(0L, now),
        )
        assertEquals(
            "UTC 时间应按 Asia/Shanghai 格式化",
            "2026-11-28 16:00:00",
            BackupDateGrouping.format(now, ZoneId.of("Asia/Shanghai")),
        )
    }

    @Test fun allocatesSmallestFreeSuffixAcrossDenseAndSparseNames() {
        val base = "Android15 虚拟机"
        // 0..199 全被占用：下一个空位应是 200。
        val occupied = listOf(base) + (1..199).map { "$base($it)" }
        val corrected = checkNotNull(VmInstanceNamePolicy.correct(base, occupied, maxLength))
        assertEquals("密集占用时最小空位应为 200", "$base(200)", corrected.value)
        assertTrue(
            "纠正事件消息应包含新名字，实际为：${corrected.event}",
            checkNotNull(corrected.event).contains(corrected.value),
        )
        // List.minus(element)：从占用集合里移除 (3)，最小空位应回落到 3。
        assertEquals(
            "移除 (3) 后应重新占用 3",
            "$base(3)",
            VmInstanceNamePolicy.correct(base, occupied - "$base(3)", maxLength)?.value,
        )
        // 输入本身已带 (1) 后缀，仍应在 base 命名空间下分配 200。
        assertEquals(
            "已带 (1) 后缀的输入仍应使用 base 命名空间分配",
            "$base(200)",
            VmInstanceNamePolicy.correct("$base(1)", occupied, maxLength)?.value,
        )
    }

    @Test fun checksNormalizedKeysAndTruncatedCandidates() {
        // 输入 " É   VM " 归一化到 NFD/小写后与占用集 ["e\u0301 vm", "é vm(1)"] 冲突，
        // 应分配下一个空位 (2)。
        assertEquals(
            "NFD/NFC 归一化后应视为同一名字",
            "É VM(2)",
            VmInstanceNamePolicy.correct(" É   VM ", listOf("e\u0301 vm", "é vm(1)"), maxLength)?.value,
        )
        // maxLength 以 Unicode 码点计：base 用 24 个 emoji，截断到 21 个 emoji 后拼上 (2)。
        val base = "😀".repeat(maxLength)
        assertEquals(
            "截断应按 Unicode 码点（非 UTF-16 单元）计算",
            "😀".repeat(21) + "(2)",
            VmInstanceNamePolicy.correct(base, listOf(base, "😀".repeat(21) + "(1)"), maxLength)?.value,
        )
        assertNull("空白输入应返回 null", VmInstanceNamePolicy.correct("  ", emptyList(), maxLength))
        assertEquals(
            "默认名 = 显示名 + ' 虚拟机'",
            "Android 15 虚拟机",
            VmInstanceNamePolicy.defaultName("Android 15", maxLength),
        )
    }
}
