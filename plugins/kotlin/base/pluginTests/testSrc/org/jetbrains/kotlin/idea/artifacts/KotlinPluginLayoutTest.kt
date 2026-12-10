// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.artifacts

import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.StandardProgressIndicatorBase
import com.intellij.openapi.util.Computable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifactConstants.OLD_FAT_JAR_KOTLIN_JPS_PLUGIN_CLASSPATH_ARTIFACT_ID
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinArtifactsDownloader
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class KotlinPluginLayoutTest {
    companion object {
        private val projectFixture = projectFixture()
    }

    @Test
    fun `test hardcoded bundled kotlin jps plugin classpath is correct`() {
        val remoteArtifactClasspath = ProgressManager.getInstance().runProcess(
            Computable {
                KotlinArtifactsDownloader.downloadMavenArtifacts(
                    @Suppress("DEPRECATION") OLD_FAT_JAR_KOTLIN_JPS_PLUGIN_CLASSPATH_ARTIFACT_ID,
                    KotlinPluginLayout.standaloneCompilerVersion.kotlinVersion.toString(),
                    projectFixture.get(),
                    ProgressManager.getInstance().progressIndicator,
                    additionalMavenRepos = listOf(
                        RemoteRepositoryDescription(
                            "intellij-dependencies",
                            "IntelliJ Dependencies",
                            "https://cache-redirector.jetbrains.com/maven/ultimate-public"
                        )
                    )
                )
            }, StandardProgressIndicatorBase()
        ).sorted()
        assertEquals(1, remoteArtifactClasspath.size)
        assertTrue(remoteArtifactClasspath[0].name.startsWith(@Suppress("DEPRECATION") OLD_FAT_JAR_KOTLIN_JPS_PLUGIN_CLASSPATH_ARTIFACT_ID))
    }
}
