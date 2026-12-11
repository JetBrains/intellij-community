// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.maven.importer

import com.intellij.codeInsight.hints.InlayDumpUtil
import com.intellij.codeInsight.hints.declarative.impl.util.DeclarativeHintsDumpUtil
import com.intellij.codeInsight.hints.declarative.impl.views.TextInlayPresentationEntry
import com.intellij.maven.testFramework.fixtures.MavenVersionArguments
import com.intellij.maven.testFramework.fixtures.assertContain
import com.intellij.maven.testFramework.fixtures.createProjectSubDir
import com.intellij.maven.testFramework.fixtures.createProjectSubFile
import com.intellij.maven.testFramework.fixtures.getModule
import com.intellij.maven.testFramework.fixtures.importProjectAsync
import com.intellij.maven.testFramework.fixtures.mavenDomFixture
import com.intellij.maven.testFramework.fixtures.projectPath
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.idea.maven.execution.MavenRunner
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifacts
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.maven.KotlinMavenImportingTestBase.TestVersions
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.ArgumentsSource
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

@TestApplication
@ParameterizedClass
@ArgumentsSource(MavenVersionArguments::class)
class MavenCompilerPluginsDslTest(mavenVersion: String, modelVersion: String) {
    private val maven by mavenDomFixture(mavenVersion, modelVersion)

    @Test
    fun testAllOpenInlays(): Unit = timeoutRunBlocking(2.minutes) {
        val testData = KotlinRoot.DIR.resolve("maven/tests/testData/inlays/allOpenDsl.kt")
        val sourceText = InlayDumpUtil.removeInlays(testData.readText())
        val file = maven.createProjectSubFile("src/main/kotlin/Test.kt", sourceText)
        importProject(ALL_OPEN_DSL)

        withContext(Dispatchers.EDT) {
            maven.fixture.configureFromExistingVirtualFile(file)
        }
        maven.fixture.doHighlighting()

        val actualText = withContext(Dispatchers.EDT) {
            DeclarativeHintsDumpUtil.dumpHints(sourceText, maven.fixture.editor) { presentation ->
                presentation.getEntries().joinToString("") { (it as TextInlayPresentationEntry).text }
            }
        }
        KotlinTestUtils.assertEqualsToFile(testData, actualText)
    }

    @Test
    fun testAllOpenDslRequiresKotlin2520(): Unit = timeoutRunBlocking(2.minutes) {
        importProject(ALL_OPEN_DSL, kotlinVersion = "2.5.10")
        assertCompilerPlugins(emptyList(), emptyList())

        importProject(
            """
            <compilerPlugins><plugin>all-open</plugin></compilerPlugins>
            <pluginOptions><option>all-open:annotation=test.Open</option></pluginOptions>
            """.trimIndent(),
            kotlinVersion = "2.5.10"
        )
        assertCompilerPlugins(listOf(KotlinArtifacts.allopenCompilerPluginPath), listOf(ALL_OPEN_OPTION))
    }

    @Test
    fun testAllOpenInFacet() = importAndCheckCompilerPlugins(
        ALL_OPEN_DSL,
        listOf(KotlinArtifacts.allopenCompilerPluginPath),
        listOf(ALL_OPEN_OPTION)
    )

    @Test
    fun testNoArgInFacet() = importAndCheckCompilerPlugins(
        """
        <noArg>
            <annotations><annotation>test.NoArg</annotation></annotations>
            <invokeInitializers>true</invokeInitializers>
        </noArg>
        """.trimIndent(),
        listOf(KotlinArtifacts.noargCompilerPluginPath),
        listOf(
            "plugin:org.jetbrains.kotlin.noarg:annotation=test.NoArg",
            "plugin:org.jetbrains.kotlin.noarg:invokeInitializers=true"
        )
    )

    @Test
    fun testSamWithReceiverInFacet() = importAndCheckCompilerPlugins(
        "<samWithReceiver><annotations><annotation>test.Receiver</annotation></annotations></samWithReceiver>",
        listOf(KotlinArtifacts.samWithReceiverCompilerPluginPath),
        listOf("plugin:org.jetbrains.kotlin.samWithReceiver:annotation=test.Receiver")
    )

    @Test
    fun testLombokInFacet() {
        val lombokConfig = maven.projectPath.resolve("lombok.config")
        importAndCheckCompilerPlugins(
            "<lombok><config>lombok.config</config></lombok>",
            listOf(KotlinArtifacts.lombokCompilerPluginPath),
            listOf("plugin:org.jetbrains.kotlin.lombok:config=$lombokConfig")
        )
    }

    @Test
    fun testSerializationInFacet() = importAndCheckCompilerPlugins(
        "<serialization/>",
        listOf(KotlinArtifacts.kotlinxSerializationCompilerPluginPath),
        emptyList()
    )

    @Test
    fun testDataFrameInFacet() = importAndCheckCompilerPlugins(
        """
        <dataframe>
            <disableTopLevelExtensionProperties>TRUE</disableTopLevelExtensionProperties>
            <schemasPath>schemas</schemasPath>
        </dataframe>
        """.trimIndent(),
        listOf(KotlinArtifacts.kotlinDataFrameCompilerPluginPath),
        listOf(
            "plugin:org.jetbrains.kotlin.dataframe:disableTopLevelExtensionProperties=true",
            "plugin:org.jetbrains.kotlin.dataframe:schemasPath=schemas"
        )
    )

    @Test
    fun testSpringInFacet() = importAndCheckCompilerPlugins(
        "<spring/>",
        listOf(KotlinArtifacts.allopenCompilerPluginPath),
        listOf("plugin:org.jetbrains.kotlin.allopen:annotation=org.springframework.stereotype.Component"),
        strictPluginOptionsCheck = false
    )

    @Test
    fun testJpaInFacet() = importAndCheckCompilerPlugins(
        "<jpa/>",
        listOf(KotlinArtifacts.allopenCompilerPluginPath, KotlinArtifacts.noargCompilerPluginPath),
        listOf(
            "plugin:org.jetbrains.kotlin.allopen:annotation=jakarta.persistence.Entity",
            "plugin:org.jetbrains.kotlin.noarg:annotation=jakarta.persistence.Entity"
        ),
        strictPluginOptionsCheck = false
    )

    private fun importAndCheckCompilerPlugins(
        configuration: String,
        classpaths: List<Path>,
        options: List<String>,
        strictPluginOptionsCheck: Boolean = true
    ): Unit = timeoutRunBlocking(2.minutes) {
        importProject(configuration)
        assertCompilerPlugins(classpaths, options, strictPluginOptionsCheck)
    }

    private suspend fun assertCompilerPlugins(
        expectedPluginClasspath: List<Path>,
        expectedOptions: List<String>,
        strictPluginOptionsCheck: Boolean = true
    ) {
        val arguments = readAction {
            val facet = requireNotNull(KotlinFacet.get(maven.getModule("project")))
            requireNotNull(facet.configuration.settings.compilerArguments)
        }
        assertEquals(
            expectedPluginClasspath.map { it.fileName.toString() }.sorted(),
            arguments.pluginClasspaths.orEmpty().map { Path.of(it).fileName.toString() }.sorted(),
            "Compiler plugin classpaths"
        )
        val actualOptions = arguments.pluginOptions.orEmpty().asList()
        if (strictPluginOptionsCheck) {
            assertEquals(expectedOptions.sorted(), actualOptions.sorted(), "Compiler plugin options")
        } else {
            assertContain(actualOptions, expectedOptions)
        }
    }

    private suspend fun importProject(configuration: String, kotlinVersion: String = "2.5.20") {
        maven.createProjectSubDir("src/main/kotlin")
        // This prevents JPS downloads during import and kotlin-maven-plugin isn't downloaded during import
        MavenRunner.getInstance(maven.project).settings.isDelegateBuildToMaven = true
        maven.importProjectAsync(
            """
            <groupId>test</groupId>
            <artifactId>project</artifactId>
            <version>1.0</version>
            <dependencies>
                <dependency>
                    <groupId>org.jetbrains.kotlin</groupId>
                    <artifactId>kotlin-stdlib</artifactId>
                    <version>${TestVersions.Kotlin.LATEST_STABLE}</version>
                </dependency>
            </dependencies>
            <build>
                <sourceDirectory>src/main/kotlin</sourceDirectory>
                <plugins>
                    <plugin>
                        <groupId>org.jetbrains.kotlin</groupId>
                        <artifactId>kotlin-maven-plugin</artifactId>
                        <version>$kotlinVersion</version>
                        <configuration>$configuration</configuration>
                        <executions>
                            <execution><goals><goal>compile</goal></goals></execution>
                        </executions>
                    </plugin>
                </plugins>
            </build>
            """.trimIndent()
        )
    }

    companion object {
        private const val ALL_OPEN_DSL = "<allOpen><annotations><annotation>test.Open</annotation></annotations></allOpen>"
        private const val ALL_OPEN_OPTION = "plugin:org.jetbrains.kotlin.allopen:annotation=test.Open"
    }
}
