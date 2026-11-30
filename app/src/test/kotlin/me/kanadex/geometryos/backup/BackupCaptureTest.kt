// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors
package me.kanadex.geometryos.backup

import java.nio.file.Paths
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stopped instance links can outlive the APK installation that created them.
 *
 * [isDeclaredNativeLink] must therefore accept declared native libraries whose
 * absolute path lives under a *previous* app install (same package prefix), while
 * still rejecting undeclared roots, mismatched file names, path traversal, and
 * non-absolute inputs.
 */
class BackupCaptureTest {
    private val linkName = "liba15vm-source-linker.so"
    private val pkg = "me.kanadex.versebox"

    @Test fun acceptsDeclaredLibrariesFromThePreviousAppInstall() {
        val oldInstall = "/data/app/~~old-container/me.kanadex.versebox-old-install/lib/arm64/liba15vm-source-linker.so"
        assertTrue(
            "previous-install path with matching package prefix and file name should be accepted",
            isDeclaredNativeLink(
                oldInstall,
                linkName,
                pkg,
                listOf(Paths.get("/data/app/current/lib/arm64")),
            ),
        )
    }

    @Test fun rejectsUndeclaredPathsFilesAndTraversal() {
        val currentRoot = Paths.get("/data/app/current/lib/arm64")

        // 1) 当前安装根目录下的声明库：应接受
        assertTrue(
            "declared root + matching name should be accepted",
            isDeclaredNativeLink(
                "/data/app/current/lib/arm64/liba15vm-source-linker.so",
                linkName, pkg, listOf(currentRoot),
            ),
        )

        // 2) 包名不同、且未声明任何根：应拒绝
        assertFalse(
            "package prefix mismatch with no declared roots must be rejected",
            isDeclaredNativeLink(
                "/data/app/~~old/me.kanadex.other-old/lib/arm64/liba15vm-source-linker.so",
                linkName, pkg, emptyList(),
            ),
        )

        // 3) 包名匹配但文件名不匹配：应拒绝
        assertFalse(
            "matching package but different file name must be rejected",
            isDeclaredNativeLink(
                "/data/app/~~old/me.kanadex.versebox-old/lib/arm64/liba10vm-source-linker.so",
                linkName, pkg, emptyList(),
            ),
        )

        // 4) 包名路径里包含 ".." 穿越：应拒绝
        assertFalse(
            "path traversal ('..') inside package directory must be rejected",
            isDeclaredNativeLink(
                "/data/app/~~old/me.kanadex.versebox-../lib/arm64/liba15vm-source-linker.so",
                linkName, pkg, emptyList(),
            ),
        )

        // 5) 完全无关的绝对路径：应拒绝
        assertFalse(
            "absolute path outside app data must be rejected",
            isDeclaredNativeLink("/etc/passwd", linkName, pkg, emptyList()),
        )

        // 6) 相对路径：应拒绝
        assertFalse(
            "relative path must be rejected",
            isDeclaredNativeLink("relative/liba15vm-source-linker.so", linkName, pkg, emptyList()),
        )
    }
}
