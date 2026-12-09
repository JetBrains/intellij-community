// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir

import com.intellij.util.text.VersionComparatorUtil
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KotlinRuntimeLibraryUtilTest {

    @Test
    fun testOutdatedRuntime() {
        outdated("1.0.0-beta1-001", "0.12.15")
        outdated("1.0.0-beta1-001", "0.152.16")

        outdated("1.0.0-beta-1001", "0.12.15")
        outdated("1.0.0-beta-1000", "0.152.16")

        notOutdated("1.0.0-beta1-001", "1.0.0-beta1-001")

        notOutdated("1.0.0", "1.0.0")
        notOutdated("1.0.1", "1.0.1")

        outdated("1.0.0-beta1-002", "1.0.0-beta1-001")
        outdated("1.0.0-beta1-010", "1.0.0-beta1-009")
        outdated("1.0.0-beta1-100", "1.0.0-beta1-099")
        outdated("1.0.0-beta2-000", "1.0.0-beta1-999")
        outdated("1.1.0-beta1-000", "1.0.9-beta9-999")
        outdated("2.0.0-beta1-000", "1.9.9-beta9-999")

        outdated("1.0.0-beta-1001", "1.0.0-beta-1000")
        outdated("1.0.0-beta-1010", "1.0.0-beta-1009")
        outdated("1.0.0-beta-1100", "1.0.0-beta-1099")
        outdated("1.0.0-beta-2000", "1.0.0-beta-1999")
        outdated("1.0.1-beta-1001", "1.0.0-beta-9999")
        outdated("1.1.0-beta-1001", "1.0.9-beta-9999")
        outdated("2.0.0-beta-1001", "1.9.9-beta-9999")
    }

    private fun outdated(bundledRuntime: String, library: String) {
        assertTrue(
            isRuntimeOutdated(library, bundledRuntime),
            "Should be outdated: bundled=$bundledRuntime, library=$library"
        )
    }

    private fun notOutdated(bundledRuntime: String, library: String) {
        assertFalse(
            isRuntimeOutdated(library, bundledRuntime),
            "Should NOT be outdated: bundled=$bundledRuntime, library=$library"
        )
    }
}

private fun isRuntimeOutdated(libraryVersion: String?, runtimeVersion: String): Boolean {
    return libraryVersion == null || libraryVersion.startsWith("internal-") != runtimeVersion.startsWith("internal-") ||
            VersionComparatorUtil.compare(runtimeVersion.substringBefore("-release-"), libraryVersion) > 0
}
