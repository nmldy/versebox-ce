// SPDX-License-Identifier: GPL-3.0-only
package me.kanadex.geometryos.shared

import io.a10vm.runtime.VmDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖 [VmListProjection] 的排序、搜索过滤与快照有效性判定：
 *  - 创建时间 / 启动时间 / 名称三种排序在升/降方向下的结果；
 *  - 搜索只对当前顺序做过滤，且改名与删除要立刻生效；
 *  - 同一实例在"改名重新投影"后仍以引用等价保留；
 *  - [VmListRows.isCurrent] 依据 (query, order) 判定快照是否对应当前状态。
 */
class VmListOrderTest {
    private fun vm(id: String, name: String, created: Long, booted: Long) = VmDevice(
        id = id, name = name, romId = "android15", root = "devices/$id",
        runtimeDir = "devices/$id/vm", windowDir = "devices/$id/native-window",
        createdAt = created, bootAt = booted,
    )

    @Test fun sortsByTimeAndNameInBothDirections() {
        val rows = listOf(vm("1", "Beta", 100, 0), vm("2", "Alpha", 200, 400), vm("3", "Alpine", 200, 300))
        val projection = VmListProjection()

        // 下面的 fixture 被故意构造为"三种排序恰好得到同一结果 [2, 3, 1]"：
        //   默认（创建时间倒序）：2(200), 3(200), 1(100)  —— 同创建时间按 id 次序
        //   启动时间倒序：       2(400), 3(300), 1(0)
        //   名称升序：           Alpha, Alpine, Beta
        // 将来改动 fixture 时请同时更新此注释，避免"期望值相同"被误认为复制粘贴错误。
        assertEquals(
            "默认排序（创建时间倒序）结果不符",
            listOf("2", "3", "1"),
            projection.visible(rows, VmListOrder(), "").map { it.id },
        )
        assertEquals(
            "启动时间倒序结果不符",
            listOf("2", "3", "1"),
            projection.visible(rows, VmListOrder(VmListOrder.Field.Booted), "").map { it.id },
        )
        assertEquals(
            "名称升序结果不符",
            listOf("2", "3", "1"),
            projection.visible(
                rows,
                VmListOrder(VmListOrder.Field.Name, VmListOrder.Direction.Ascending),
                "",
            ).map { it.id },
        )
        assertEquals(
            "名称降序（默认方向）结果不符",
            listOf("1", "3", "2"),
            projection.visible(rows, VmListOrder(VmListOrder.Field.Name), "").map { it.id },
        )
    }

    @Test fun reordersRenamedRowsAndPreservesUnchangedInstancesAcrossEdits() {
        val first = vm("1", "Alpha", 100, 0)
        val second = vm("2", "Beta", 200, 0)
        val order = VmListOrder(VmListOrder.Field.Name, VmListOrder.Direction.Ascending)
        val projection = VmListProjection()
        assertEquals(
            "初始按名称升序应为 [1, 2]",
            listOf("1", "2"),
            projection.visible(listOf(first, second), order, "").map { it.id },
        )

        val renamed = first.copy(name = "Zulu")
        val inserted = vm("3", "Gamma", 300, 0)
        val updated = projection.visible(listOf(renamed, second.copy(), inserted), order, "")
        assertEquals("改名+插入后按名称升序应为 [2, 3, 1]", listOf("2", "3", "1"), updated.map { it.id })
        // Beta(second) 未变、未改名，应被原样保留（引用等价），而不是被重新构造。
        assertSame("未变更的实例应保持引用等价", second, updated.first())

        assertEquals(
            "移除 second 后应为 [3, 1]",
            listOf("3", "1"),
            projection.visible(listOf(renamed, inserted), order, "").map { it.id },
        )
        // 全角 "ＺＵＬＵ" 应匹配 "Zulu"（查询归一化），命中 1。
        assertEquals(
            "全角查询应归一化后命中 Zulu",
            listOf("1"),
            projection.visible(listOf(renamed, inserted), order, "ＺＵＬＵ").map { it.id },
        )
    }

    @Test fun normalizesQueriesAndRestoresPreferenceValue() {
        val rows = listOf(vm("1", "Android 15 虚拟机", 1, 1), vm("2", "Android 10 虚拟机", 2, 2))
        val projection = VmListProjection()
        // 查询中的连续空格应被折叠；"android   15" 只命中 "Android 15 虚拟机"。
        assertEquals(
            "连续空格应被折叠后命中单个结果",
            listOf("1"),
            projection.visible(rows, VmListOrder(), " android   15 ").map { it.id },
        )
        assertEquals(
            "decode('Name/Ascending') 应还原为 Name + Ascending",
            VmListOrder(VmListOrder.Field.Name, VmListOrder.Direction.Ascending),
            VmListOrder.decode("Name/Ascending"),
        )
    }

    // 搜索不是另一次列表装配：查询只是现有顺序上的过滤，改名与删除要立刻反映在结果里。
    @Test fun searchFiltersTheCurrentOrderAndFollowsRenamesAndDeletes() {
        val rows = listOf(
            vm("1", "工作机", 500, 900),
            vm("2", "测试机 A", 400, 800),
            vm("3", "测试机 B", 300, 0),
            vm("4", "游戏机", 200, 700),
            vm("5", "备份机", 100, 600),
        )
        val projection = VmListProjection()
        val byCreated = VmListOrder()
        assertEquals(
            "无过滤时按创建时间倒序应为 [1..5]",
            listOf("1", "2", "3", "4", "5"),
            projection.visible(rows, byCreated, "").map { it.id },
        )
        assertEquals(
            "查询 '测试机' 命中 2、3（当前顺序）",
            listOf("2", "3"),
            projection.visible(rows, byCreated, "测试机").map { it.id },
        )
        assertEquals(
            "名称升序 + 查询 '测试机' 命中 2、3",
            listOf("2", "3"),
            projection.visible(
                rows,
                VmListOrder(VmListOrder.Field.Name, VmListOrder.Direction.Ascending),
                "测试机",
            ).map { it.id },
        )
        assertEquals(
            "名称降序 + 查询 '测试机' 命中 3、2",
            listOf("3", "2"),
            projection.visible(
                rows,
                VmListOrder(VmListOrder.Field.Name, VmListOrder.Direction.Descending),
                "测试机",
            ).map { it.id },
        )

        // 改名后 search 结果应立刻反映（工作机 → 测试机 C）
        val renamed = rows.map { if (it.id == "1") it.copy(name = "测试机 C") else it }
        assertEquals(
            "改名后查询 '测试机' 应命中 1、2、3",
            listOf("1", "2", "3"),
            projection.visible(renamed, byCreated, "测试机").map { it.id },
        )

        // 删除后应立刻消失（移除 3）
        val withoutB = renamed.filterNot { it.id == "3" }
        assertEquals(
            "删除 3 后查询 '测试机' 应命中 1、2",
            listOf("1", "2"),
            projection.visible(withoutB, byCreated, "测试机").map { it.id },
        )
        assertEquals(
            "全空白查询应等价于不过滤",
            withoutB.size,
            projection.visible(withoutB, byCreated, "   ").size,
        )
    }

    // 旧查询的结果不许冒充新查询的结果，页面靠这份判定决定显示结果还是加载态。
    @Test fun projectionRowsCarryTheirOwnQueryAndOrder() {
        val rows = listOf(vm("1", "Alpha", 100, 0), vm("2", "Beta", 200, 0))
        val order = VmListOrder()
        val snapshot = VmListRows("al", order, rows)
        assertTrue("(query='al', order) 应与自身一致", snapshot.isCurrent("al", order))
        assertFalse("(query='alp', order) 不应被判定为一致", snapshot.isCurrent("alp", order))
        assertFalse(
            "order.direction 变化后不应被判定为一致",
            snapshot.isCurrent("al", order.copy(direction = VmListOrder.Direction.Ascending)),
        )
    }
}
