// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.configuration

import com.intellij.configurationStore.saveProjectsAndApp
import com.intellij.facet.FacetManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.components.PathMacroManager
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.KotlinFacetSettingsProvider
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifacts
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.util.findLibrary
import org.jetbrains.kotlin.idea.base.util.invalidateProjectRoots
import org.jetbrains.kotlin.idea.compiler.configuration.Kotlin2JsCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCommonCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettings
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.configuration.configureKotlinTestFixture
import org.jetbrains.kotlin.idea.configuration.getCanBeConfiguredModules
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.macros.KotlinBundledUsageDetector
import org.jetbrains.kotlin.idea.macros.KotlinBundledUsageDetectorListener
import org.jetbrains.kotlin.idea.notification.catchNotificationText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@TestApplication
class ConfigureKotlinInTempDirTest {
    private val fixture by configureKotlinTestFixture(copyToTempDir = true)

    @TestDisposable
    lateinit var disposable: Disposable

    private val project get() = fixture.project

    private val module get() = fixture.module

    private fun checkKotlincPresence(present: Boolean = true, jpsVersionOnly: Boolean = false) {
        val file = File(project.basePath, ".idea/kotlinc.xml")
        assertEquals(present, file.exists())
        if (!present) return

        val children = JDOMUtil.load(file).children
        assertThat(children).isNotEmpty()

        val jpsSettingsElement = children.singleOrNull {
            it.getAttributeValue("name") == KotlinJpsPluginSettings::class.java.simpleName
        }

        val childrenNames = children.joinToString(prefix = "[", postfix = "]") { it.getAttributeValue("name") }
        if (jpsVersionOnly) {
            assertNotNull(jpsSettingsElement)
            assertTrue(children.size == 1, "kotlinc.xml contains not only jps settings: $childrenNames")
        } else {
            assertTrue(jpsSettingsElement == null || children.size > 1, "non-jps settings is not found: $childrenNames")
        }
    }

    /**
     * Checks `kotlinc.xml` of a project with no explicit JPS version after a save.
     * [KotlinJpsPluginSettings.validateSettings] writes the bundled JPS version only when that version has no build number.
     */
    private fun checkBundledJpsVersionPresence() {
        if (KotlinJpsPluginSettings.bundledVersion.buildNumber == null) {
            checkKotlincPresence(jpsVersionOnly = true)
            assertEquals(KotlinJpsPluginSettings.rawBundledVersion, KotlinJpsPluginSettings.getInstance(project).settings.version)
        } else {
            checkKotlincPresence(false)
        }
    }

    private fun moduleFileContent() = String(module.moduleFile!!.contentsToByteArray(), StandardCharsets.UTF_8)

    @Test
    fun testNoKotlincExistsNoSettingsRuntime10() {
        assertEquals(LanguageVersion.KOTLIN_1_0, module.languageVersionSettings.languageVersion)
        assertEquals(LanguageVersion.KOTLIN_1_0, project.languageVersionSettings.languageVersion)
        timeoutRunBlocking {
            saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
        }
        checkBundledJpsVersionPresence()
    }

    @Test
    fun testKotlinBundledAdded() {
        assertFalse(KotlinBundledUsageDetector.isKotlinBundledPotentiallyUsedInLibraries(project))

        val connection = project.messageBus.connect(disposable)

        val kotlinBundledDetected = CompletableFuture<Unit>()
        connection.subscribe(KotlinBundledUsageDetector.TOPIC, object : KotlinBundledUsageDetectorListener {
            override fun kotlinBundledDetected() {
                kotlinBundledDetected.complete(Unit)
            }
        })

        runWriteAction {
            val kotlinRuntimeLibrary = module.findLibrary { it.name == "BundledKotlinStdlib" }
            assertNotNull(kotlinRuntimeLibrary)

            with(kotlinRuntimeLibrary!!.modifiableModel) {
                addRoot(KotlinArtifacts.kotlinStdlib.absolutePath, OrderRootType.CLASSES)
                commit()
            }
        }

        connection.deliverImmediately()

        kotlinBundledDetected.get(5, TimeUnit.SECONDS)
        assertTrue(KotlinBundledUsageDetector.isKotlinBundledPotentiallyUsedInLibraries(project))
    }

    @Test
    fun testMigrationNotificationWithStdlib() {
        val notificationText =
            catchNotificationText(project, groupId = "Kotlin Migration", disposable, waitForNotificationLonger = true) {
                val languageVersionSettingsBefore = module.languageVersionSettings
                assertEquals(LanguageVersion.KOTLIN_2_2, languageVersionSettingsBefore.languageVersion)
                assertEquals(ApiVersion.KOTLIN_2_2, languageVersionSettingsBefore.apiVersion)

                val projectLanguageVersionSettingsBefore = project.languageVersionSettings
                assertEquals(LanguageVersion.KOTLIN_2_2, projectLanguageVersionSettingsBefore.languageVersion)
                assertEquals(ApiVersion.KOTLIN_2_2, projectLanguageVersionSettingsBefore.apiVersion)

                timeoutRunBlocking {
                    saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
                }
                checkKotlincPresence(true)

                KotlinCommonCompilerArgumentsHolder.getInstance(project).update {
                    languageVersion = LanguageVersion.KOTLIN_2_3.versionString
                }

                // Emulate project root change, as after changing Kotlin language settings in the preferences
                runWriteActionAndWait {
                    project.invalidateProjectRoots(RootsChangeRescanningInfo.NO_RESCAN_NEEDED)
                }

                val languageVersionSettingsAfter = module.languageVersionSettings
                assertEquals(LanguageVersion.KOTLIN_2_3, languageVersionSettingsAfter.languageVersion)
                assertEquals(ApiVersion.KOTLIN_2_2, languageVersionSettingsAfter.apiVersion)

                val projectLanguageVersionSettingsAfter = project.languageVersionSettings
                assertEquals(LanguageVersion.KOTLIN_2_3, projectLanguageVersionSettingsAfter.languageVersion)
                assertEquals(ApiVersion.KOTLIN_2_2, projectLanguageVersionSettingsAfter.apiVersion)
            }

        assertEquals(
            "Update your code to replace the use of deprecated language and library features with supported constructs<br/><br/>Detected migration:<br/>&nbsp;&nbsp;Language version: 2.2 to 2.3<br/>",
            notificationText,
        )
    }

    @Test
    fun testTwoModulesWithNonDefaultPath_doNotCopyInDefault() {
        fixture.doTestConfigureModulesWithNonDefaultSetup(fixture.jvmConfigurator)
        assertThat(getCanBeConfiguredModules(project, fixture.jsConfigurator)).isEmpty()
    }

    // The JS configurator does not work with the new klib format because it requires target platforms to be set correctly
    //fun testTwoModulesWithJSNonDefaultPath_doNotCopyInDefault() {
    //    fixture.doTestConfigureModulesWithNonDefaultSetup(fixture.jsConfigurator)
    //    assertThat(getCanBeConfiguredModules(project, fixture.jvmConfigurator)).isEmpty()
    //}

    @Test
    fun testModuleFacetChange() {
        val kotlinFacet = KotlinFacet.get(module)!!
        val languageVersionSettings = module.languageVersionSettings
        assertEquals(languageVersionSettings, module.languageVersionSettings)

        runWriteAction {
            val model = FacetManager.getInstance(module).createModifiableModel()
            model.removeFacet(kotlinFacet)
            model.commit()
        }

        assertFalse(languageVersionSettings == module.languageVersionSettings)
    }

    @Test
    fun testSimple() {
        fixture.assertNotConfigured(module, fixture.jvmConfigurator)
        fixture.jvmConfigurator.configure(project, emptyList())
        fixture.waitConfiguredAndIndexed()
        fixture.assertProperlyConfigured(module, fixture.jvmConfigurator)
    }

    @Test
    fun testNoKotlincExistsNoSettingsLatestRuntime() {
        val expectedLanguageVersion = KotlinPluginLayout.standaloneCompilerVersion.languageVersion
        assertEquals(expectedLanguageVersion, module.languageVersionSettings.languageVersion)
        assertEquals(expectedLanguageVersion, project.languageVersionSettings.languageVersion)
        timeoutRunBlocking {
            saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
        }
        checkBundledJpsVersionPresence()
    }

    @Test
    fun testKotlincExistsNoSettingsLatestRuntimeNoVersionAutoAdvance() {
        val expectedLanguageVersion = KotlinPluginLayout.standaloneCompilerVersion.languageVersion
        assertEquals(expectedLanguageVersion, module.languageVersionSettings.languageVersion)
        assertEquals(expectedLanguageVersion, project.languageVersionSettings.languageVersion)
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                KotlinCommonCompilerArgumentsHolder.getInstance(project).update {
                    autoAdvanceLanguageVersion = false
                    autoAdvanceApiVersion = false
                }
            }
            saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
        }
        checkKotlincPresence()
    }

    @Test
    fun testDropKotlincOnVersionAutoAdvance() {
        assertEquals(LanguageVersion.KOTLIN_1_4, module.languageVersionSettings.languageVersion)
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                KotlinCommonCompilerArgumentsHolder.getInstance(project).update {
                    autoAdvanceLanguageVersion = true
                    autoAdvanceApiVersion = true
                }
            }
            saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
        }
        checkBundledJpsVersionPresence()
    }

    @Test
    fun testProject107InconsistentVersionInConfig() {
        val settings = KotlinFacetSettingsProvider.getInstance(project)?.getInitializedSettings(module)
            ?: error("Facet settings are not found")

        assertEquals(false, settings.useProjectSettings)
        assertEquals(LanguageVersion.KOTLIN_1_0, settings.languageLevel!!)
        assertEquals(LanguageVersion.KOTLIN_1_0, settings.apiLevel!!)
    }

    @Test
    fun testFacetWithProjectSettings() {
        val settings = KotlinFacetSettingsProvider.getInstance(project)?.getInitializedSettings(module)
            ?: error("Facet settings are not found")

        assertEquals(true, settings.useProjectSettings)
        assertEquals(LanguageVersion.KOTLIN_1_1, settings.languageLevel!!)
        assertEquals(LanguageVersion.KOTLIN_1_1, settings.apiLevel!!)
        assertEquals(
            "-version -Xallow-kotlin-package -Xskip-metadata-version-check",
            settings.compilerSettings!!.additionalArguments
        )
    }

    @Test
    fun testLoadAndSaveProjectWithV2FacetConfig() {
        val moduleFileContentBefore = moduleFileContent()
        timeoutRunBlocking {
            saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
        }
        val moduleFileContentAfter = moduleFileContent()
        assertEquals(moduleFileContentBefore, moduleFileContentAfter)
    }

    @Test
    fun testLoadAndSaveOldNativePlatformOldNativeFacet(): Unit = doTestLoadAndSaveProjectWithFacetConfig(
        "platform=\"Native \"",
        "platform=\"Native (general) \" allPlatforms=\"Native []/Native [general]\""
    )

    @Test
    fun testLoadAndSaveOldNativePlatformNewNativeFacet(): Unit = doTestLoadAndSaveProjectWithFacetConfig(
        "platform=\"Native \" allPlatforms=\"Native []\"",
        "platform=\"Native (general) \" allPlatforms=\"Native []/Native [general]\""
    )

    //TODO(auskov): test parsing common target platform with multiple versions of java, add parsing common platforms
    @Test
    fun testLoadAndSaveProjectWithV2OldPlatformFacetConfig(): Unit = doTestLoadAndSaveProjectWithFacetConfig(
        "platform=\"JVM 1.8\"",
        "platform=\"JVM 1.8\" allPlatforms=\"JVM [1.8]\""
    )

    @Test
    fun testLoadAndSaveProjectHMPPFacetConfig(): Unit = doTestLoadAndSaveProjectWithFacetConfig(
        "platform=\"Common (experimental) \" allPlatforms=\"JS []/JVM [1.6]/Native []\"",
        "platform=\"Common (experimental) \" allPlatforms=\"JS []/JVM [1.6]/Native []/Native [general]\""
    )

    @Test
    fun testApiVersionWithoutLanguageVersion() {
        KotlinCommonCompilerArgumentsHolder.getInstance(project)
        val settings = project.languageVersionSettings
        assertEquals(ApiVersion.KOTLIN_1_1, settings.apiVersion)
    }

    @Test
    fun testUnparsableJpsVersion() {
        val kotlinBundled = PathMacroManager.getInstance(project).expandPathNonNull($$"$KOTLIN_BUNDLED$")
        assertEquals(KotlinPluginLayout.kotlincPath.toRealPath(), Path.of(kotlinBundled).toRealPath())
    }

    @Test
    fun testNoKotlincExistsNoSettingsLatestRuntimeNullizeEmptyStrings() {
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                Kotlin2JsCompilerArgumentsHolder.getInstance(project).update {
                    sourceMapPrefix = ""
                    sourceMapEmbedSources = ""
                }
            }
            saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
        }
        checkBundledJpsVersionPresence()
    }

    private fun doTestLoadAndSaveProjectWithFacetConfig(valueBefore: String, valueAfter: String) {
        val facetManager = FacetManager.getInstance(module)
        val moduleFileContentBefore = moduleFileContent()
        assertTrue(moduleFileContentBefore.contains(valueBefore))
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                facetManager.allFacets.forEach { facetManager.facetConfigurationChanged(it) }
            }
            saveProjectsAndApp(forceSavingAllSettings = true, onlyProject = project)
        }
        val moduleFileContentAfter = moduleFileContent()
        assertEquals(moduleFileContentBefore.replace(valueBefore, valueAfter), moduleFileContentAfter)
    }

}
