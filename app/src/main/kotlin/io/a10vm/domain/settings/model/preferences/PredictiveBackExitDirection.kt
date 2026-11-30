// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 InstallerX Revived contributors
package io.a10vm.domain.settings.model.preferences

/**
 * 预测性返回（Predictive Back）动画的页面退出方向。
 *
 * **[value] 是持久化 key**：会被写入 SharedPreferences / 备份文件，并可能被外部
 * 工具读取。**一经发布不得修改**——修改会导致旧数据找不到对应成员并静默回退到
 * [ALWAYS_RIGHT]。
 *
 * 约定：本枚举中每个成员的 [value] 都可由枚举名按 `lower_snake_case` 推导
 * （[FOLLOW_GESTURE] → `follow_gesture` 等），没有历史兼容例外。新增成员时请
 * 保持这一约定，除非有类似 KernelSU 那样的外部 key 兼容需求。
 */
enum class PredictiveBackExitDirection(val value: String) {
    /** 跟随用户滑动手势方向（例如左滑 → 向右退出）。 */
    FOLLOW_GESTURE("follow_gesture"),

    /** 无论从哪一侧边缘滑动，页面始终向右退出。 */
    ALWAYS_RIGHT("always_right"),

    /** 无论从哪一侧边缘滑动，页面始终向左退出。 */
    ALWAYS_LEFT("always_left"),
    ;

    companion object {
        /**
         * 根据持久化 [value] 解析出枚举成员。
         *
         * 未找到匹配项（含 `value` 为空、历史版本遗留的未知值）时返回
         * [ALWAYS_RIGHT]，因此本函数的返回类型始终非 null。
         *
         * 回退到 [ALWAYS_RIGHT]（而非直觉上更"默认"的 [FOLLOW_GESTURE]）是产品
         * 决策：在无法识别用户偏好时采用固定方向退出，而非尝试跟随无法确定的手势。
         * 修改此回退值前请先与产品侧确认。
         *
         * @param value 持久化 key，通常来自 SharedPreferences 或备份文件。
         */
        fun fromValueOrDefault(value: String): PredictiveBackExitDirection =
            entries.find { it.value == value } ?: ALWAYS_RIGHT
    }
}
