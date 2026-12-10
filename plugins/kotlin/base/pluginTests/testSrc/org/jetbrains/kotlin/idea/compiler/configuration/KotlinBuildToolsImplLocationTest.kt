// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.compiler.configuration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KotlinBuildToolsImplLocationTest {

    @Test
    fun `test the implementation directory name uses the maven artifact version`() {
        assertEquals(
            "kotlin-build-tools-impl-2.4.10",
            KotlinArtifactsDownloader.getBuildToolsImplDirectory("2.4.10-release-377").fileName.toString(),
        )
        assertEquals(
            "kotlin-build-tools-impl-2.5.0-dev-4967",
            KotlinArtifactsDownloader.getBuildToolsImplDirectory("2.5.0-dev-4967").fileName.toString(),
        )
    }

    @Test
    fun `test the implementation is available since the first supported line`() {
        assertFalse(KotlinArtifactsDownloader.isBuildToolsImplSupported("2.5.10"))
        assertTrue(KotlinArtifactsDownloader.isBuildToolsImplSupported("2.5.20"))
        assertTrue(KotlinArtifactsDownloader.isBuildToolsImplSupported("2.5.20-Beta1"))
    }

    @Test
    fun `test the legacy compiler is supported before Kotlin 2_6_0`() {
        assertTrue(KotlinArtifactsDownloader.isLegacyCompilerSupported(IdeKotlinVersion.get("2.5.255").kotlinVersion))
        assertFalse(KotlinArtifactsDownloader.isLegacyCompilerSupported(IdeKotlinVersion.get("2.6.0-dev-1234").kotlinVersion))
        assertFalse(KotlinArtifactsDownloader.isLegacyCompilerSupported(IdeKotlinVersion.get("2.6.0").kotlinVersion))
    }
}
