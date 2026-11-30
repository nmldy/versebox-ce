// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors
package me.kanadex.geometryos.boot

import io.a10vm.ui.boot.BootFault
import io.a10vm.ui.boot.BootTexts
import io.a10vm.ui.boot.BootUiState
import io.a10vm.ui.boot.RomGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.kanadex.geometryos.rom.RomGate as PayloadGate
import me.kanadex.geometryos.rom.RomSource
import me.kanadex.geometryos.rom.RomVersionEntry
import me.kanadex.versebox.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 覆盖 [BootGateSequence] 的状态机与 UI 仲裁优先级：
 *  - 选择更新 / 缺失选择弹窗的挂起与恢复；
 *  - Ready / NeedsExtract / Missing payload 三种结果的独占性；
 *  - 用户确认期间实例被删除时不得启动；
 *  - 无实例与取消必须在后续检查之前停止；
 *  - [BootUiState] 并发弹窗的优先级仲裁与 boot_event_order 的安全性校验。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BootGateSequenceTest {
    private val resources get() = RuntimeEnvironment.getApplication().resources
    private val sequence get() = BootGateSequence(resources)

    private fun entry(version: String, digest: String) = RomVersionEntry(
        key = "android10@" + version,
        id = "android10",
        version = version,
        displayName = "Android 10",
        source = RomSource.Imported,
        apiLevel = 29,
        available = true,
        payloadSha256 = digest.repeat(64),
    )

    private val current = entry("1.0", "a")
    private val newer = entry("1.1", "b")

    @Test
    fun updateSuspendsSelectionAndNavigationOnBothResponses() = runBlocking {
        // 分别模拟用户在 ShowUpdate 上回答 false / true；两种回答下流程都应挂起选择与导航，
        // 直至第二个弹窗（ShowMissingSelection）被应答。
        for (confirmed in listOf(false, true)) {
            val updateShown = CompletableDeferred<Unit>()
            val missingShown = CompletableDeferred<Unit>()
            val answerUpdate = CompletableDeferred<Boolean>()
            val answerMissing = CompletableDeferred<Boolean>()
            var reads = 0
            val result = async(start = CoroutineStart.UNDISPATCHED) {
                sequence.run(
                    { current.ref },
                    { reads++; listOf(current.copy(payloadSha256 = "c".repeat(64)), newer) },
                    { error("Missing selection must preempt payload inspection") },
                ) { gate ->
                    when (gate.event) {
                        BootEvent.ShowUpdate -> { updateShown.complete(Unit); answerUpdate.await() }
                        BootEvent.ShowMissingSelection -> { missingShown.complete(Unit); answerMissing.await() }
                        else -> error(gate.event.name)
                    }
                }
            }
            updateShown.await()
            assertEquals("ShowUpdate 应答前应已读取一次列表", 1, reads)
            assertFalse("ShowUpdate 应答前不应弹出 ShowMissingSelection", missingShown.isCompleted)

            answerUpdate.complete(confirmed)
            missingShown.await()
            assertFalse("ShowMissingSelection 应答前 sequence 不应完成", result.isCompleted)
            assertEquals("ShowMissingSelection 弹出时应已再次读取列表", 2, reads)

            answerMissing.complete(true)
            assertEquals(BootGateSequence.Result.OpenVersions, result.await())
        }
    }

    @Test
    fun readyRepairAndMissingPayloadHaveExclusiveResults() = runBlocking {
        val expected = mapOf(
            PayloadGate.Ready to BootGateSequence.Result.Start,
            PayloadGate.NeedsExtract to BootGateSequence.Result.Repair(current.key, current.rowId),
            PayloadGate.Missing to BootGateSequence.Result.OpenRomList,
        )
        for ((payload, result) in expected) {
            val shown = mutableListOf<BootEvent>()
            assertEquals(
                "payload=$payload 时应返回 $result",
                result,
                sequence.run(
                    { current.ref },
                    { listOf(current, newer) },
                    { BootGateSequence.Inspection(payload, current.key, current.rowId) },
                ) { shown += it.event; false },
            )
            val expectedShown = if (payload == PayloadGate.Missing) {
                listOf(BootEvent.ShowUpdate, BootEvent.ShowMissingPayload)
            } else {
                listOf(BootEvent.ShowUpdate)
            }
            assertEquals("payload=$payload 时弹窗序列不符", expectedShown, shown)
        }
    }

    @Test
    fun deletedDuringUpdateAcknowledgementDoesNotStart() = runBlocking {
        var entries = listOf(current, newer)
        val shown = mutableListOf<BootEvent>()
        val result = sequence.run(
            { current.ref },
            { entries },
            { error("Unexpected inspection") },
        ) {
            shown += it.event
            entries = listOf(newer)
            false
        }
        assertEquals(BootGateSequence.Result.OpenVersions, result)
        assertEquals(listOf(BootEvent.ShowUpdate, BootEvent.ShowMissingSelection), shown)
    }

    @Test
    fun noInstanceAndCancellationStopBeforeFurtherChecks() = runBlocking {
        assertEquals(
            BootGateSequence.Result.NoInstance,
            sequence.run(
                { null },
                { error("Unexpected scan") },
                { error("Unexpected inspection") },
                { error("Unexpected prompt") },
            ),
        )
        val wait = CompletableDeferred<Boolean>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            sequence.run(
                { current.ref },
                { listOf(current, newer) },
                { error("Unexpected inspection") },
            ) { wait.await() }
            error("Cancelled sequence must not produce an effect")
        }
        job.cancelAndJoin()
    }

    @Test
    fun xmlArbitratesConcurrentDialogsAndRejectsUnsafeOrder() {
        val state = BootUiState(
            romGate = RomGate(BootEvent.ShowUpdate, "update", "body", "OK"),
            fault = BootFault.Other("failure"),
            alert = BootTexts.alert("runtime"),
            busy = true,
            message = "snapshot",
        )
        val visible = sequence.visible(state)
        assertNotNull("romGate 应优先于 fault/alert/busy/message", visible.romGate)
        assertNull("romGate 存在时 fault 不应可见", visible.fault)
        assertNull("romGate 存在时 alert 不应可见", visible.alert)
        assertFalse("romGate 存在时 busy 应被抑制", visible.busy)
        assertNull("romGate 存在时 message 不应可见", visible.message)

        assertNotNull("romGate 为空时 fault 应可见", sequence.visible(state.copy(romGate = null)).fault)
        assertNotNull(
            "romGate/fault 均为空时 alert 应可见",
            sequence.visible(state.copy(romGate = null, fault = null)).alert,
        )
        assertTrue(
            "romGate/fault/alert 均为空时 busy 应保留",
            sequence.visible(state.copy(romGate = null, fault = null, alert = null)).busy,
        )

        val names = resources.getStringArray(R.array.boot_event_order)
        assertThrows(IllegalArgumentException::class.java) {
            BootGateSequence(names.reversedArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            BootGateSequence(names + names.first())
        }
    }
}
