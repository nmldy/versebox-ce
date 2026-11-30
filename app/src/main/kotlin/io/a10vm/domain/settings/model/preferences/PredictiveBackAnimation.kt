// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 InstallerX Revived contributors
package io.a10vm.domain.settings.model.preferences

/**
 * 预测性返回（Predictive Back）动画风格。
 *
 * **[value] 是持久化 key**：会被写入 SharedPreferences / 备份文件，并可能被外部
 * 工具（如 KernelSU 相关的迁移脚本）读取。**一经发布不得修改**——修改会导致旧数据
 * 找不到对应成员并静默回退到 [MIUIX]。
 *
 * 命名说明：本枚举历史上混用了 PascalCase（[None] / [Scale] / [Classic]）与
 * 全大写（[AOSP] / [MIUIX]）。为保持公共 API 兼容，本轮不统一大小写；
 * 若未来进行 major 版本重命名，请同步在所有调用点替换并保留 `value` 不变。
 */
enum class PredictiveBackAnimation(val value: String) {
    /** 关闭动画。 */
    None("none"),

    /** 接近原生 AOSP 的预测性返回动画。 */
    AOSP("aosp"),

    /** Miuix 风格（也是未识别 [value] 时的回退项）。 */
    MIUIX("miuix"),

    /** 缩放动画。 */
    Scale("scale"),

    /**
     * 经典 KernelSU 风格动画。
     *
     * 注意：其 [value] 是 `"ksu_classic"` 而非 `"classic"`，这是为了兼容既有的
     * KernelSU 生态持久化 key，**不是笔误**。修改此字符串会静默破坏已保存的用户设置。
     */
    Classic("ksu_classic"),
    ;

    companion object {
        /**
         * 根据持久化 [value] 解析出枚举成员。
         *
         * 未找到匹配项（含 `value` 为空、历史版本遗留的未知值）时返回 [MIUIX]，
         * 因此本函数的返回类型始终非 null。
         *
         * @param value 持久化 key，通常来自 SharedPreferences 或备份文件。
         */
        fun fromValueOrDefault(value: String): PredictiveBackAnimation =
            entries.find { it.value == value } ?: MIUIX
    }
}
