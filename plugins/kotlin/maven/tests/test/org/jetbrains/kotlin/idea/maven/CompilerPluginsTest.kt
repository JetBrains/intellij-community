// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.maven

import com.intellij.jarRepository.RemoteRepositoriesConfiguration
import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.maven.testFramework.fixtures.MavenVersionArguments
import com.intellij.maven.testFramework.fixtures.assertModules
import com.intellij.maven.testFramework.fixtures.importProjectAsync
import com.intellij.maven.testFramework.fixtures.testRootDisposable
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifacts
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinArtifactsDownloader
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettings
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.maven.compilerPlugin.toJpsVersionAgnosticKotlinBundledPath
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.ArgumentsSource
import java.nio.file.Path

@TestApplication
@ParameterizedClass
@ArgumentsSource(MavenVersionArguments::class)
class CompilerPluginsTest(mavenVersion: String, modelVersion: String) :
    KotlinMavenImportingTestBase(mavenVersion, modelVersion) {
    @Test
    fun testCompilerPlugins() = runBlocking {
        maven.importProjectAsync(
            """
                    <groupId>test</groupId>
                    <artifactId>project</artifactId>
                    <version>1.0.0</version>

                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.jetbrains.kotlin</groupId>
                                <artifactId>kotlin-maven-plugin</artifactId>
                                <version>$kotlinVersion</version>
                                <configuration>
                                    <compilerPlugins>
                                        <plugin>kotlinx-serialization</plugin>
                                        <plugin>all-open</plugin>
                                        <plugin>lombok</plugin>
                                        <plugin>jpa</plugin>
                                        <plugin>noarg</plugin>
                                        <plugin>sam-with-receiver</plugin>
                                    </compilerPlugins>
                                </configuration>
                            </plugin>
                        </plugins>
                    </build>
                """
        )

        Assertions.assertEquals(
            "",
            facetSettings.compilerSettings!!.additionalArguments
        )
        maven.assertModules("project")
        assertEquals(
            listOf(
                KotlinArtifacts.allopenCompilerPluginPath,
                KotlinArtifacts.kotlinxSerializationCompilerPluginPath,
                KotlinArtifacts.lombokCompilerPluginPath,
                KotlinArtifacts.noargCompilerPluginPath,
                KotlinArtifacts.samWithReceiverCompilerPluginPath,
            ).map { it.toJpsVersionAgnosticKotlinBundledPath() },
            facetSettings.compilerArguments?.pluginClasspaths?.sorted()
        )
    }

    /**
     * The Build Tools API runner compiles through the embeddable compiler, which relocates the IntelliJ classes a
     * non-embeddable plugin jar refers to, so the import resolves the embeddable artifacts of the JPS Kotlin version
     * instead of keeping the jars of the bundled distribution (KTIJ-41432).
     *
     * The project is built with the pre-release IDE compiler version instead of a fixed dev build number: the dev
     * repositories drop old dev builds, so a fixed number stops resolving, while the repositories that serve the
     * IDE keep the artifacts of the version the IDE is developed against. The test runs only while that version has
     * a Build Tools API implementation, as the Gradle test of this behavior is gated by `@PluginTargetVersions`.
     */
    @Test
    fun testCompilerPluginsWithBuildToolsApi() = runBlocking {
        val ideKotlinVersion = KotlinPluginLayout.ideCompilerVersion.rawVersion
        Registry.get("kotlin.jps.use.build.tools.api").setValue(true, maven.testRootDisposable)
        Assumptions.assumeTrue(
            KotlinArtifactsDownloader.isBuildToolsApiEnabled(ideKotlinVersion),
            "the IDE compiler $ideKotlinVersion has no Build Tools API implementation",
        )
        RemoteRepositoriesConfiguration.getInstance(project).repositories = listOf(
            RemoteRepositoryDescription(
                "central",
                "Maven Central repository",
                "https://cache-redirector.jetbrains.com/repo.maven.apache.org/maven2/",
            ),
            RemoteRepositoryDescription(
                "kotlin-dev",
                "Kotlin dev builds repository",
                "https://cache-redirector.jetbrains.com/maven.pkg.jetbrains.space/kotlin/p/kotlin/dev",
            ),
            RemoteRepositoryDescription(
                "experimental",
                "experimental repository for dev versions",
                "https://cache-redirector.jetbrains.com/maven/ultimate-public",
            ),
        )

        maven.importProjectAsync(
            """
                    <groupId>test</groupId>
                    <artifactId>project</artifactId>
                    <version>1.0.0</version>

                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.jetbrains.kotlin</groupId>
                                <artifactId>kotlin-maven-plugin</artifactId>
                                <version>$ideKotlinVersion</version>
                                <configuration>
                                    <compilerPlugins>
                                        <plugin>kotlinx-serialization</plugin>
                                        <plugin>all-open</plugin>
                                        <plugin>lombok</plugin>
                                        <plugin>jpa</plugin>
                                        <plugin>no-arg</plugin>
                                        <plugin>sam-with-receiver</plugin>
                                        <plugin>assignment</plugin>
                                        <plugin>kotlin-dataframe</plugin>
                                    </compilerPlugins>
                                </configuration>
                            </plugin>
                        </plugins>
                    </build>
                """
        )

        maven.assertModules("project")

        val pluginClasspaths = facetSettings.compilerArguments?.pluginClasspaths
            ?: error("'compilerArguments?.pluginClasspaths' must not be null")
        val expectedVersion = IdeKotlinVersion.opt(KotlinJpsPluginSettings.jpsVersion(project))?.artifactVersion
            ?: error("the JPS Kotlin version must parse")
        assertEquals(
            EMBEDDABLE_ARTIFACT_IDS.sorted(),
            pluginClasspaths.map { path ->
                val jarName = Path.of(path).fileName.toString()
                val artifactId = EMBEDDABLE_ARTIFACT_IDS.firstOrNull { jarName.startsWith("$it-") }
                    ?: error("$path is not an embeddable compiler plugin jar")
                assertEquals("$artifactId-$expectedVersion.jar", jarName)
                artifactId
            }.sorted(),
        )
    }

    private companion object {
        val EMBEDDABLE_ARTIFACT_IDS = listOf(
            "kotlin-allopen-compiler-plugin-embeddable",
            "kotlin-assignment-compiler-plugin-embeddable",
            "kotlin-dataframe-compiler-plugin-embeddable",
            "kotlin-lombok-compiler-plugin-embeddable",
            "kotlin-noarg-compiler-plugin-embeddable",
            "kotlin-sam-with-receiver-compiler-plugin-embeddable",
            "kotlin-serialization-compiler-plugin-embeddable",
        )
    }
}
