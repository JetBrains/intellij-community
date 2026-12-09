// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.quickfix

import com.intellij.facet.FacetManager
import com.intellij.facet.impl.FacetUtil
import com.intellij.ide.IdeEventQueue
import com.intellij.jarRepository.JarRepositoryManager
import com.intellij.jarRepository.RepositoryLibraryType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.modules
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.impl.jar.JarFileSystemImpl
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.config.CompilerSettings.Companion.DEFAULT_ADDITIONAL_ARGUMENTS
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.util.findLibrary
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCommonCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCompilerSettings
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.configuration.findApplicableConfigurator
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.idea.facet.getRuntimeLibraryVersion
import org.jetbrains.kotlin.idea.projectConfiguration.LibraryJarDescriptor
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.configureKotlinFacet
import org.jetbrains.kotlin.idea.test.runAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

@TestApplication
@Disabled
class UpdateConfigurationQuickFixTest {
    private val myFixture by sharedCodeInsightFixture(projectFixture)

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testModuleLanguageVersion(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        configureRuntime("mockRuntime11")
        resetProjectSettings(LanguageVersion.KOTLIN_1_0)
        myFixture.configureByText("foo.kt", "val x get() = 1")
        // create facet to trigger "Set module language version" instead of "Set project language version"
        withContext(Dispatchers.EDT) { configureKotlinFacet(myFixture.module) }

        assertEquals(LanguageVersion.KOTLIN_1_0, myFixture.module.languageVersionSettings.languageVersion)
        myFixture.launchAction(myFixture.findSingleIntention("Set module language version to 1.1"))
        assertEquals(LanguageVersion.KOTLIN_1_1, myFixture.module.languageVersionSettings.languageVersion)
    }

    @Test
    fun testProjectLanguageVersion(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        configureRuntime("mockRuntime11")
        resetProjectSettings(LanguageVersion.KOTLIN_1_0)
        myFixture.configureByText("foo.kt", "val x get() = 1")

        myFixture.launchAction(myFixture.findSingleIntention("Set project language version to 1.1"))

        assertEquals("1.1", KotlinCommonCompilerArgumentsHolder.getInstance(myFixture.project).settings.languageVersion)
        assertEquals("1.0", KotlinCommonCompilerArgumentsHolder.getInstance(myFixture.project).settings.apiVersion)
    }

    @Test
    fun testIncreaseLangAndApiLevel(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        configureRuntime("mockRuntime11")
        resetProjectSettings(LanguageVersion.KOTLIN_1_0)
        myFixture.configureByText("foo.kt", "val x = <caret>\"s\"::length")

        myFixture.launchAction(myFixture.findSingleIntention("Set project language version to 1.1"))

        assertEquals("1.1", KotlinCommonCompilerArgumentsHolder.getInstance(myFixture.project).settings.languageVersion)
        assertEquals("1.1", KotlinCommonCompilerArgumentsHolder.getInstance(myFixture.project).settings.apiVersion)
    }

    @Test
    fun testIncreaseLangAndApiLevel_10(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        configureRuntime("mockRuntime106")
        resetProjectSettings(LanguageVersion.KOTLIN_1_0)
        myFixture.configureByText("foo.kt", "val x = <caret>\"s\"::length")

        myFixture.launchAction(myFixture.findSingleIntention("Set project language version to 1.1"))

        assertEquals("1.1", KotlinCommonCompilerArgumentsHolder.getInstance(myFixture.project).settings.languageVersion)
        assertEquals("1.1", KotlinCommonCompilerArgumentsHolder.getInstance(myFixture.project).settings.apiVersion)

        val actualVersion = getRuntimeLibraryVersion(myFixture.module)?.kotlinVersion
        assertEquals(KotlinPluginLayout.standaloneCompilerVersion.kotlinVersion, actualVersion)
    }

    @Test
    fun testIncreaseLangLevelFacet_10(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        configureRuntime("mockRuntime106")
        resetProjectSettings(LanguageVersion.KOTLIN_1_0)
        withContext(Dispatchers.EDT) {
            configureKotlinFacet(myFixture.module) {
                settings.languageLevel = LanguageVersion.KOTLIN_1_0
                settings.apiLevel = LanguageVersion.KOTLIN_1_0
            }
        }
        myFixture.configureByText("foo.kt", "val x = <caret>\"s\"::length")

        assertEquals(LanguageVersion.KOTLIN_1_0, myFixture.module.languageVersionSettings.languageVersion)
        myFixture.launchAction(myFixture.findSingleIntention("Set module language version to 1.1"))
        assertEquals(LanguageVersion.KOTLIN_1_1, myFixture.module.languageVersionSettings.languageVersion)

        val actualVersion = getRuntimeLibraryVersion(myFixture.module)
        assertEquals(KotlinPluginLayout.standaloneCompilerVersion.artifactVersion, actualVersion?.artifactVersion)
    }

    @Test
    fun testAddKotlinReflect(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // The configurator uses a stable Kotlin version which has kotlin-reflect available on maven-central
        val configurator = findApplicableConfigurator(myFixture.project.modules.first())
        withContext(Dispatchers.EDT) { configurator.configure(myFixture.project, emptyList()) }
        myFixture.configureByText(
            "foo.kt", """class Foo(val prop: Any) {
                fun func() {}
            }

            fun y01() = Foo::prop.gett<caret>er
            """
        )
        myFixture.launchAction(myFixture.findSingleIntention("Add 'kotlin-reflect.jar' to the classpath"))
        var i = 0
        while (JarRepositoryManager.hasRunningTasks()) {
            Thread.sleep(100)
            if (i++ > 100) {
                error("Timeout error")
            }
        }
        withContext(Dispatchers.EDT) { IdeEventQueue.getInstance().flushQueue() }
        val kotlinRuntime = myFixture.module.findLibrary { LibraryJarDescriptor.REFLECT_JAR.findExistingJar(it) != null }
        assertNotNull(kotlinRuntime)
        val sources = kotlinRuntime!!.getFiles(OrderRootType.SOURCES)
        assertThat(sources.map { it.name }).contains(
            "kotlin-reflect-${KotlinPluginLayout.standaloneCompilerVersion.artifactVersion}-sources.jar"
        )
    }

    private suspend fun configureRuntime(path: String) {
        val name = if (path == "mockRuntime106") "kotlin-runtime.jar" else "kotlin-stdlib.jar"
        val sourcePath = when (path) {
            "actualRuntime" -> TestKotlinArtifacts.kotlinStdlib.toFile()
            else -> File(IDEA_TEST_DATA_DIR, "configuration/$path/$name")
        }

        val tempFile = File(tempDir.toFile(), name)
        FileUtil.copy(sourcePath, tempFile)
        val tempVFile = StandardFileSystems.local().refreshAndFindFileByPath(tempFile.absolutePath) ?: error("Can't find file: $tempFile")

        withContext(Dispatchers.EDT) {
            ConfigLibraryUtil.addLibrary(myFixture.module, "KotlinJavaRuntime") {
                (this as LibraryEx.ModifiableModelEx).kind = RepositoryLibraryType.REPOSITORY_LIBRARY_KIND
                this.properties = LibraryJarDescriptor.RUNTIME_JDK8_JAR.repositoryLibraryProperties

                val jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(tempVFile) ?: error("Root not found for $tempVFile")
                addRoot(jarRoot, OrderRootType.CLASSES)
            }
        }
    }

    private fun resetProjectSettings(version: LanguageVersion) {
        KotlinCompilerSettings.getInstance(myFixture.project).update {
            additionalArguments = DEFAULT_ADDITIONAL_ARGUMENTS
        }
        KotlinCommonCompilerArgumentsHolder.getInstance(myFixture.project).update {
            languageVersion = version.versionString
            apiVersion = version.versionString
        }
    }

    @AfterEach
    fun tearDown(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        runAll(
            { resetProjectSettings(KotlinPluginLayout.standaloneCompilerVersion.languageVersion) },
            {
                timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                    FacetManager.getInstance(myFixture.module).getFacetByType(KotlinFacetType.TYPE_ID)?.let {
                        FacetUtil.deleteFacet(it)
                    }
                }
            },
            {
                timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                    OrderEnumerator.orderEntries(myFixture.module).forEachLibrary {
                        ConfigLibraryUtil.removeLibrary(myFixture.module, it.name!!)
                    }
                }
            },
            { JarFileSystemImpl.cleanupForNextTest() },
        )
    }

    companion object {
        private val projectFixture = sharedCodeInsightProjectFixture()
    }
}
