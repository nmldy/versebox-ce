// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 InstallerX Revived contributors
package io.a10vm.domain.settings.model.preferences

import android.os.Build
import io.a10vm.domain.settings.model.preferences.theme.PaletteStyle
import io.a10vm.domain.settings.model.preferences.theme.ThemeColorSpec
import io.a10vm.domain.settings.model.preferences.theme.ThemeMode

/**
 * 主题相关 UI 状态的共享数据类。
 *
 * **不变性契约**：所有字段均为 `val` 且类型均为不可变（Boolean / Int / enum），
 * `data class` 生成的 `equals`/`hashCode`/`copy`/`componentN` 覆盖全部 12 个字段。
 * 因此：
 *
 * - 任一字段变化（包括 [isLoaded]）都会得到不等的新实例，触发订阅方刷新；
 * - 若订阅方使用 `distinctUntilChanged` 或 Compose 重组，需自行判断 [isLoaded]
 *   抖动是否应被视作"状态变化"（这属于上层决策，非本类约束）。
 *
 * **默认值的求值时机**：每个字段的默认值在"构造时未显式传入该参数"时求值。
 * 其中 [useBlur] 的默认值依赖 `Build.VERSION.SDK_INT`，**必须保持每次构造时求值**
 * ——不要提取到伴生对象，否则同一 JVM 内不同 `@Config(sdk=...)` 的测试会拿到
 * 第一次求值后固定下来的错误默认值。
 */
data class ThemeState(
    /**
     * 是否已从持久化层完成加载。
     *
     * 为 false 时，其余字段是**占位默认值**，不反映用户实际设置；UI 应显示加载态，
     * 不要在此时根据其它字段做出"用户选择了什么"的判断。
     */
    val isLoaded: Boolean = false,

    /**
     * 是否启用 Miuix（小米风格）主题整体外观。
     *
     * 与 [useMiuixMonet] 的关系（是否互斥、是否存在依赖）由上层主题装配逻辑决定，
     * 本类只透传值。
     */
    val useMiuix: Boolean = false,

    /** 明暗模式（SYSTEM / LIGHT / DARK）。 */
    val themeMode: ThemeMode = ThemeMode.SYSTEM,

    /** 调色板风格（Tonal Spot / Neutral / Vibrant 等）。 */
    val paletteStyle: PaletteStyle = PaletteStyle.TonalSpot,

    /**
     * 颜色方案版本（如 SPEC_2021 / SPEC_2025）。
     *
     * 默认 [ThemeColorSpec.SPEC_2025] 是当前产品基线；若未来引入 SPEC_2026，
     * 请在主题层同时提供迁移路径，不要静默更换本默认值。
     */
    val colorSpec: ThemeColorSpec = ThemeColorSpec.SPEC_2025,

    /**
     * 是否启用 Monet 动态取色（从壁纸派生主题色）。
     *
     * 与 [useMiuixMonet] 的叠加/互斥语义由上层主题装配逻辑决定，本类不约束。
     */
    val useDynamicColor: Boolean = true,

    /**
     * 是否在 Miuix 风格下使用 Monet 取色。
     *
     * 具体是否与 [useDynamicColor] / [useMiuix] 联合生效，由上层主题装配逻辑决定。
     */
    val useMiuixMonet: Boolean = false,

    /** 是否使用 Apple 风格的浮动底栏。 */
    val useAppleFloatingBar: Boolean = false,

    /**
     * 主题种子色（ARGB Int）。
     *
     * 默认值见 [DEFAULT_SEED_COLOR]；用户修改后由上层持久化并覆盖此字段。
     */
    val seedColor: Int = DEFAULT_SEED_COLOR,

    /**
     * 是否启用模糊（blur）效果。
     *
     * 默认值依赖运行时的 `Build.VERSION.SDK_INT`：Android 13（TIRAMISU）及以上默认
     * 启用。**必须保持此处原地求值**——提取到伴生对象会导致同一 JVM 内不同
     * `@Config(sdk=...)` 的 Robolectric 测试间默认值被首次求值固定。
     */
    val useBlur: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,

    /**
     * 预测性返回动画风格。
     *
     * 默认 [PredictiveBackAnimation.MIUIX] 与
     * [PredictiveBackAnimation.fromValueOrDefault] 的回退值保持一致。若调整其中
     * 一处，请同步另一处以维持"未识别持久化值时视觉一致"的行为。
     */
    val predictiveBackAnimation: PredictiveBackAnimation = PredictiveBackAnimation.MIUIX,

    /**
     * 预测性返回的页面退出方向。
     *
     * 默认 [PredictiveBackExitDirection.ALWAYS_RIGHT] 与
     * [PredictiveBackExitDirection.fromValueOrDefault] 的回退值保持一致。若调整
     * 其中一处，请同步另一处。
     */
    val predictiveBackExitDirection: PredictiveBackExitDirection = PredictiveBackExitDirection.ALWAYS_RIGHT,
) {
    companion object {
        /**
         * 默认主题种子色：Material Purple 500（0xFF6750A4），与 Material Theme
         * Builder 的默认种子一致。
         *
         * 使用普通 `val`（非 `const val`）：`0xFF6750A4` 是 Long 字面量，需要
         * `.toInt()` 截断为 ARGB int，而 `const val` 的初始化器不允许方法调用。
         * 伴生对象仅在首次访问时求值一次，后续构造使用同一值。
         */
        val DEFAULT_SEED_COLOR: Int = 0xFF6750A4.toInt()
    }
}
