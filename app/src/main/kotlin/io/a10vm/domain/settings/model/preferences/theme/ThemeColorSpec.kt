// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 InstallerX Revived contributors
package io.a10vm.domain.settings.model.preferences.theme

/**
 * 主题颜色规范版本（Material 3 / Expressive）。
 *
 * **持久化契约**：[fromValueOrDefault] 以枚举常量名（`name`）作为持久化 key，
 * 因此**重命名枚举常量会导致已持久化的用户设置静默失配并回退到 [SPEC_2025]**。
 * 若未来需要重命名，请先引入独立的 `value` 字符串字段或写迁移脚本。
 *
 * **分层约定**：本枚举只表示用户的**偏好** spec。某个偏好是否最终生效，还要经
 * [PaletteStyle.effectiveSpec] 按风格的支持列表过滤——例如 [SPEC_2026] 目前只有
 * [PaletteStyle.Cmf] 支持。本枚举不负责裁决兼容性。
 *
 * **展示文案**：[displayName] 是硬编码英文展示名，供 UI 直接显示。若 UI 需
 * 本地化，请在 UI 层建立 `ThemeColorSpec → @StringRes` 映射，不要依赖 domain
 * 层的英文字符串。
 */
enum class ThemeColorSpec(val displayName: String) {
    /** Material 3 原始规范（2021）。 */
    SPEC_2021("Material 3 (2021)"),

    /**
     * Material 3 Expressive（2025）。
     *
     * 产品当前基线：既作为 [ThemeState.colorSpec][io.a10vm.domain.settings.model.preferences.ThemeState.colorSpec]
     * 的默认值，也作为 [fromValueOrDefault] 的未识别回退值。**两处必须同步修改**。
     */
    SPEC_2025("Expressive (2025)"),

    /**
     * 2026 规范。
     *
     * 目前只有 [PaletteStyle.Cmf] 支持；其它风格的 [PaletteStyle.effectiveSpec] 会
     * 将偏好过滤回 [SPEC_2025]。在扩展开关前，请先确认已在所有相关
     * [PaletteStyle] 中补充支持。
     */
    SPEC_2026("Spec 2026"),
    ;

    companion object {
        /**
         * 根据持久化 key（枚举常量名）解析出枚举成员。
         *
         * 未找到匹配项（含空字符串、历史版本遗留的未知值）时返回 [SPEC_2025]，
         * 因此本函数返回类型始终非 null。
         *
         * **回退值选择依据**：[SPEC_2025] 是产品当前基线；[SPEC_2026] 是可选前沿
         * 规范，不作为未知值的默认。修改此回退值前请先与产品侧确认。
         *
         * 匹配大小写敏感——持久化格式约定为枚举常量名的原样字符串。
         *
         * @param value 持久化 key，通常来自 SharedPreferences 或备份文件。
         */
        fun fromValueOrDefault(value: String): ThemeColorSpec =
            entries.find { it.name == value } ?: SPEC_2025
    }
}
