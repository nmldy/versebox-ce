// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2025-2026 VerseBox contributors
package io.a10vm.core.env

import io.a10vm.core.device.model.Level
import me.kanadex.versebox.BuildConfig

/**
 * 编译期常量。对应 InstallerX 的 core/env/AppConfig：
 * 只暴露「关于页要显示的版本信息」和「是否启用文件日志」这类与构建有关的事实。
 *
 * VerseBox 的运行记录走记录中心（RecordCollector → records.db + 归档目录），
 * 不再另开一套文件日志，所以 [IS_LOG_ENABLED] 恒为 false，关于页的日志开关按原逻辑不显示。
 *
 * 命名说明：本对象全部成员均为常量语义，按 Kotlin 编码规范统一使用 UPPER_SNAKE_CASE。
 * 历史名 [isLogEnabled] 作为已弃用的兼容别名保留，其值、语义与 [IS_LOG_ENABLED] 完全一致。
 */
object AppConfig {
    /**
     * 运行时稳定性等级。
     *
     * 不能声明为 `const val`：值是一个对象引用（[Level.UNSTABLE] / [Level.STABLE]），
     * 而 `const val` 仅允许 String 与基本类型。release 构建中 [BuildConfig.DEBUG] 被
     * R8 折叠为 false，该三元表达式在字节码层面只剩 `Level.STABLE` 赋值。
     */
    val LEVEL: Level = if (BuildConfig.DEBUG) Level.UNSTABLE else Level.STABLE

    /**
     * 应用版本名（例如 `1.2.3`）。
     *
     * 不能声明为 `const val`：[BuildConfig.VERSION_NAME] 是 AGP 生成的 Java
     * `static final String`，Kotlin 编译器**不**将其视为编译期常量，
     * 因此只能以普通 `val` 初始化。初始化发生在 [AppConfig] 类加载时，只执行一次。
     */
    val VERSION_NAME: String = BuildConfig.VERSION_NAME

    /**
     * 应用版本号（例如 `1234`）。
     *
     * 不能声明为 `const val`：理由同 [VERSION_NAME]，且 [BuildConfig.VERSION_CODE]
     * 是 `int`，需显式拓宽为 `long`；该拓宽发生在类加载时，只执行一次。
     */
    val VERSION_CODE: Long = BuildConfig.VERSION_CODE.toLong()

    /**
     * 是否启用基于文件的调试日志。**恒为 false**。
     *
     * VerseBox 的统一日志通道是 RecordCollector（records.db + 归档目录），
     * 不再另开文件日志。保留此常量是为了维持「关于页日志开关」的既有显示逻辑
     * ——该开关读取本值，恒 false 时按设计不显示。
     *
     * 之所以能声明为 `const val`：值是字面量 `false`，是 Kotlin 编译期常量，
     * 会在调用点内联；若将来改为可配置，需要把这里改成普通 `val` 并从 Gradle 注入。
     */
    const val IS_LOG_ENABLED: Boolean = false

    /**
     * 已弃用的历史别名，等价于 [IS_LOG_ENABLED]。
     *
     * 保留原因：向后兼容既有调用方。新代码请使用 [IS_LOG_ENABLED]。
     * 值为 `false`，与原实现完全一致；调用点会被编译期内联为 `false`，
     * 不会引入运行时开销。
     */
    @Deprecated(
        message = "Use AppConfig.IS_LOG_ENABLED instead.",
        replaceWith = ReplaceWith("AppConfig.IS_LOG_ENABLED"),
        level = DeprecationLevel.WARNING,
    )
    const val isLogEnabled: Boolean = IS_LOG_ENABLED
}
