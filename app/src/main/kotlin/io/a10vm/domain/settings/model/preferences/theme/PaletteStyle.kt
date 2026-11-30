// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 InstallerX Revived contributors
package io.a10vm.domain.settings.model.preferences.theme

/**
 * 调色板风格。
 *
 * **持久化契约**：[fromValueOrDefault] 以枚举常量名（`name`）作为持久化 key，
 * 因此**重命名枚举常量会导致已持久化的用户设置静默失配并回退到 [TonalSpot]**。
 * 若未来需要重命名（例如统一为 `UPPER_SNAKE_CASE`），请先引入独立的 `value`
 * 字符串字段或写迁移脚本，不要直接改 `name`。
 *
 * **展示文案**：[displayName] 是硬编码英文展示名，供 UI 直接显示；[desc] 目前
 * 所有常量均为空字符串，为未来补充描述预留。若 UI 需要本地化，请在 UI 层建立
 * `PaletteStyle → @StringRes` 映射，不要依赖 domain 层的英文字符串。
 */
enum class PaletteStyle(val displayName: String, val desc: String = "") {
    TonalSpot("Tonal Spot"),
    Neutral("Neutral"),
    Vibrant("Vibrant"),
    Expressive("Expressive"),
    Rainbow("Rainbow"),
    FruitSalad("FruitSalad"),
    Monochrome("Monochrome"),
    Fidelity("Fidelity"),
    Content("Content"),
    Cmf("CMF"),
    ;

    /**
     * 本风格支持的 [ThemeColorSpec] 列表。
     *
     * **顺序约定**：列表必须按 spec 版本**从旧到新**排列。[effectiveSpec] 使用
     * `last()` 作为"用户偏好不被支持时的回退值"，因此 `last()` 必须是本风格支持
     * 的最新 spec。新增 spec 或调整支持列表时，请把新版本追加在末尾。
     *
     * **缓存策略**：`by lazy` 在 `<clinit>` 完成后首次访问时求值一次，避免
     * `effectiveSpec` 每次调用都新建两个 List。**不要**改为构造期直接求值
     * （`val supportedSpecs = when (this) { ... }`）——枚举常量构造期间其静态字段
     * 尚未赋值，`this == TonalSpot` 会读到 null。
     */
    val supportedSpecs: List<ThemeColorSpec> by lazy {
        when (this) {
            TonalSpot, Neutral, Vibrant, Expressive ->
                listOf(ThemeColorSpec.SPEC_2021, ThemeColorSpec.SPEC_2025)

            Cmf -> listOf(ThemeColorSpec.SPEC_2026)

            // 显式列举（不使用 else）——未来新增枚举常量时，编译器会强制要求在
            // 此处归类，避免被静默归入 SPEC_2021。
            Rainbow, FruitSalad, Monochrome, Fidelity, Content ->
                listOf(ThemeColorSpec.SPEC_2021)
        }
    }

    /**
     * 在用户偏好 [preferredSpec] 与本风格支持的 spec 之间求交集后的生效 spec。
     *
     * 若 [preferredSpec] 在 [supportedSpecs] 中，原样返回；否则回退到
     * [supportedSpecs] 的最后一个（即本风格支持的最新 spec）。**不修改**用户的
     * 持久化偏好——调用方仍可在下一风格切换时沿用原偏好。
     */
    fun effectiveSpec(preferredSpec: ThemeColorSpec): ThemeColorSpec {
        // 本地缓存 supportedSpecs，避免懒加载 getter 被调用两次。
        val specs = supportedSpecs
        return preferredSpec.takeIf { it in specs } ?: specs.last()
    }

    companion object {
        /**
         * 根据持久化 key（枚举常量名）解析出枚举成员。
         *
         * 未找到匹配项（含空字符串、历史版本遗留的未知值）时返回 [TonalSpot]，
         * 因此本函数返回类型始终非 null。
         *
         * 匹配大小写敏感——持久化格式约定为枚举常量名的原样字符串。
         */
        fun fromValueOrDefault(value: String): PaletteStyle =
            entries.find { it.name == value } ?: TonalSpot
    }
}
