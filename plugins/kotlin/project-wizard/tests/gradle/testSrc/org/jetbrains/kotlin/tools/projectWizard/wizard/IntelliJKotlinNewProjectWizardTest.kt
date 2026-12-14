// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.tools.projectWizard.wizard

import com.intellij.application.options.CodeStyle
import com.intellij.ide.projectWizard.NewProjectWizardConstants.Language.JAVA
import com.intellij.ide.projectWizard.NewProjectWizardConstants.Language.KOTLIN
import com.intellij.ide.projectWizard.NewProjectWizard
import com.intellij.ide.projectWizard.ProjectWizardJdkIntent
import com.intellij.ide.projectWizard.createModuleFromTemplateBlocking
import com.intellij.ide.projectWizard.createProjectFromTemplateBlocking
import com.intellij.ide.projectWizard.projectWizardFixture
import com.intellij.ide.wizard.NewProjectWizardBaseData.Companion.baseData
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.java.library.getMavenCoordinates
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.modules
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ui.configuration.DefaultModulesProvider
import com.intellij.openapi.roots.ui.configuration.ModulesProvider
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.withValue
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.testFramework.assertion.moduleAssertion.ModuleAssertions.assertModules
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.TestObservation
import com.intellij.testFramework.assertEqualsToFile
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testNameFixture
import com.intellij.testFramework.useProject
import com.intellij.ui.UiInterceptors
import com.intellij.ui.UiInterceptors.UiInterceptor
import com.intellij.util.SystemProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.VersionView
import org.jetbrains.kotlin.config.apiVersionView
import org.jetbrains.kotlin.config.languageVersionView
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.base.util.decapitalizeAsciiOnly
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.compiler.configuration.Kotlin2JvmCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCommonCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.formatter.KotlinObsoleteCodeStyle
import org.jetbrains.kotlin.idea.formatter.KotlinObsoleteStyleGuide
import org.jetbrains.kotlin.idea.formatter.KotlinOfficialStyleGuide
import org.jetbrains.kotlin.idea.formatter.ProjectCodeStyleImporter
import org.jetbrains.kotlin.idea.formatter.kotlinCodeStyleDefaults
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.idea.test.TestMetadataUtil.getTestData
import org.jetbrains.kotlin.idea.test.addDependency
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.tools.projectWizard.IntelliJKotlinNewProjectWizardData.Companion.kotlinData
import org.jetbrains.kotlin.tools.projectWizard.Versions
import org.jetbrains.kotlin.tools.projectWizard.wizard.ui.StdlibVersionChooserDialog
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.net.URL
import kotlin.time.Duration.Companion.minutes

@TestApplication
@TestRoot("project-wizard/tests")
@TestMetadata("testData")
class IntelliJKotlinNewProjectWizardTest {
    companion object {
        private const val ONBOARDING_TIPS_SEARCH_STR = "with your caret at the highlighted text"

        private val projectFixture = projectFixture(openAfterCreation = true)
    }

    private val contentRootFixture = tempPathFixture()
    private val contentRootPath by contentRootFixture

    // the wizard of each project and module gets the content root as its directory, as in `NewProjectWizardTestCase`
    private val wizards by projectWizardFixture(projectFixture, contentRootFixture) { project, _ ->
        val modulesProvider = if (project == null) ModulesProvider.EMPTY_MODULES_PROVIDER else DefaultModulesProvider(project)
        NewProjectWizard(project, modulesProvider, contentRootPath.toString())
    }

    private val testName by testNameFixture()

    private val contentRoot: File
        get() = contentRootPath.toFile()

    private lateinit var mySdk: Sdk
    private lateinit var otherSdk: Sdk
    private lateinit var testDisposable: Disposable

    private lateinit var kotlinVersion: IdeKotlinVersion

    private fun copyTestData() {
        val testFolderPath = getTestDataFolder()
        testFolderPath.walkBottomUp().forEach { f ->
            if (!f.isFile || f.name.endsWith(".after")) return@forEach
            val relativePath = testFolderPath.toPath().relativize(f.toPath()).toString()
            val targetPath = contentRoot.resolve(relativePath)
            f.copyTo(targetPath)
        }
    }

    private fun getOutputFile(path: String): File {
        return File(contentRoot, path)
    }

    private fun assertCorrectContent() {
        val testFolderPath = getTestDataFolder()
        testFolderPath.walkBottomUp().forEach { f ->
            if (!f.isFile || !f.name.endsWith(".after")) return@forEach
            val outputName = f.name.removeSuffix(".after")
            val relativePath = testFolderPath.toPath().relativize(f.toPath()).toString().removeSuffix(".after")
            val pathInProject = File(contentRoot, relativePath)
            assertTrue(
                pathInProject.exists() && pathInProject.isFile,
                "Expected ${outputName} file to exist in output, but it could not be found.",
            )
            assertEqualsToFile("Expected correct file after generation", f, pathInProject.readText())
        }
    }

    @BeforeEach
    fun setUp() {
        wizards.removeOtherSdks()
        testDisposable = Disposer.newDisposable()
        kotlinVersion = IdeKotlinVersion.parse(Versions.KOTLIN.text).getOrThrow()
        copyTestData()

        mySdk = IdeaTestUtil.getMockJdk21()
        otherSdk = IdeaTestUtil.getMockJdk18()
        val jdkTable = ProjectJdkTable.getInstance()
        runWriteActionAndWait {
            jdkTable.addJdk(mySdk, testDisposable)
            jdkTable.addJdk(otherSdk, testDisposable)
        }
        IndexingTestUtil.waitUntilIndexesAreReady(wizards.project)
    }

    @AfterEach
    fun tearDown() {
        runAll(
            // needed because creating Kotlin projects alters the code style
            { CodeStyle.getDefaultSettings().clearCodeStyleSettings() },
            { KotlinSdkType.removeKotlinSdkInTests() },
            { Disposer.dispose(testDisposable) },
        )
    }

    private fun getTestFolderName(): String {
        return testName.removePrefix("test").decapitalizeAsciiOnly()
    }

    private fun getTestDataFolder(): File {
        val testData = getTestData(IntelliJKotlinNewProjectWizardTest::class.java)
        return File(testData, "jpsNewProjectWizard/${getTestFolderName()}")
    }

    private fun resolvePathInProject(path: String): File {
        return contentRoot.toPath().resolve(path.replace("/", File.separator)).toFile()
    }

    private fun NewProjectWizardStep.setWizardData(
        name: String,
        relativePath: String,
        addSampleCode: Boolean,
        useCompactProjectStructure: Boolean = true,
        sdk: Sdk = mySdk
    ) {
        val kotlinData = kotlinData!!
        kotlinData.name = name
        kotlinData.path = contentRoot.toPath().resolve(relativePath).toCanonicalPath()
        kotlinData.buildSystem = "IntelliJ"
        kotlinData.jdkIntent = ProjectWizardJdkIntent.fromJdk(sdk)
        kotlinData.addSampleCode = addSampleCode
        kotlinData.useCompactProjectStructure = useCompactProjectStructure
    }

    private fun createProjectWithData(
        name: String = "project",
        addSampleCode: Boolean = false,
        useCompactProjectStructure: Boolean = true
    ): Project {
        return timeoutRunBlocking(1.minutes) {
            TestObservation.awaitProjectActivity(wizards.project) {
                wizards.createProjectFromTemplate(KOTLIN) {
                    it.setWizardData(
                        name = name,
                        relativePath = "",
                        addSampleCode = addSampleCode,
                        useCompactProjectStructure = useCompactProjectStructure,
                    )
                }
            }
        }
    }

    private fun runProjectTestCase(
        name: String = "project",
        addSampleCode: Boolean = false,
        useCompactProjectStructure: Boolean = true,
        f: (Project) -> Unit = { }
    ) {
        createProjectWithData(name, addSampleCode, useCompactProjectStructure).useProject { project ->
            assertCorrectContent()
            assertEquals(1, project.modules.size)
            project.assertHasKotlinJavaRuntime()
            assertModules(project, "project")
            project.modules.first().checkCorrectSourceRoots("project", useCompactProjectStructure)
            project.checkKotlinSettings()
            val mainModule = project.modules.first { it.name == "project" }
            assertEquals(mySdk, ProjectRootManager.getInstance(project).projectSdk)
            assertEquals(mySdk, ModuleRootManager.getInstance(mainModule).sdk)
            project.assertHasOfficialCodeStyle()
            f(project)
        }
    }

    private fun Project.findLibrary(name: String): Library? {
        val libraries = LibraryTablesRegistrar.getInstance().getLibraryTable(this)
        return libraries.libraries.singleOrNull { it.name.equals(name) }
    }

    private fun Project.assertDoesNotHaveKotlinJavaRuntime() {
        assertNull(findLibrary("KotlinJavaRuntime"))
    }

    private fun Project.assertHasKotlinJavaRuntime() {
        val kotlinRuntime = findLibrary("KotlinJavaRuntime")
        assertNotNull(kotlinRuntime, "Project should contain Kotlin runtime")
        assertEquals("kotlin-stdlib", kotlinRuntime!!.getMavenCoordinates()?.artifactId)
    }

    private fun Project.assertHasOfficialCodeStyle(expected: Boolean = true) {
        val styleSettings = CodeStyle.getSettings(this)
        if (expected) {
            assertEquals(KotlinOfficialStyleGuide.CODE_STYLE_ID, styleSettings.kotlinCodeStyleDefaults())
        } else {
            assertNotEquals(KotlinOfficialStyleGuide.CODE_STYLE_ID, styleSettings.kotlinCodeStyleDefaults())
        }
    }

    private fun assertSamePath(expected: String, actual: String) {
        assertEquals(expected.replace("/", File.separator), actual.replace("/", File.separator))
    }

    private fun Project.checkKotlinSettings(
        expectedJvmTarget: String? = "1.8",
        expectedApiVersion: String? = kotlinVersion.apiVersion.toString(),
        expectedLanguageVersion: String? = kotlinVersion.languageVersion.toString()
    ) {
        val jvmSettings = Kotlin2JvmCompilerArgumentsHolder.getInstance(this).settings
        assertEquals(expectedJvmTarget, jvmSettings.jvmTarget)
        val commonSettings = KotlinCommonCompilerArgumentsHolder.getInstance(this).settings
        assertEquals(expectedApiVersion, commonSettings.apiVersion)
        assertEquals(expectedLanguageVersion, commonSettings.languageVersion)
    }

    private fun Project.updateKotlinSettings(
        jvmTarget: String,
        apiVersion: String,
        languageVersion: String
    ) {
        Kotlin2JvmCompilerArgumentsHolder.getInstance(this).update {
            this.jvmTarget = jvmTarget
        }
        KotlinCommonCompilerArgumentsHolder.getInstance(this).update {
            this.apiVersionView = VersionView.Specific(ApiVersion.parse(apiVersion)!!)
            this.languageVersionView = VersionView.Specific(ApiVersion.parse(languageVersion)!!)
        }
        checkKotlinSettings(jvmTarget, apiVersion, languageVersion)
    }

    private fun Project.createModuleWithData(
        name: String = "module",
        relativePath: String,
        addSampleCode: Boolean = false,
        useCompactProjectStructure: Boolean = true,
        sdk: Sdk = mySdk
    ): Module {
        val module = wizards.createModuleFromTemplateBlocking(this, KOTLIN) {
            (it as NewProjectWizardStep).setWizardData(
                name = name,
                relativePath = relativePath,
                addSampleCode = addSampleCode,
                useCompactProjectStructure = useCompactProjectStructure,
                sdk = sdk
            )
        }
        return module
    }

    private fun Module.checkCorrectSourceRoots(pathToModule: String, useCompactProjectStructure: Boolean) {
        val contentEntries = ModuleRootManager.getInstance(this).contentEntries
        assertEquals(1, contentEntries.size)
        val sourceFolders = contentEntries.first().sourceFolders
        assertEquals(4, sourceFolders.size)
        val mainSource = sourceFolders.find { it.rootType == JavaSourceRootType.SOURCE }
        assertNotNull(mainSource)
        val resourceSource = sourceFolders.find { it.rootType == JavaResourceRootType.RESOURCE }
        assertNotNull(resourceSource)
        val testSource = sourceFolders.find { it.rootType == JavaSourceRootType.TEST_SOURCE }
        assertNotNull(testSource)
        val testResourceSource = sourceFolders.find { it.rootType == JavaResourceRootType.TEST_RESOURCE }
        assertNotNull(testResourceSource)
        if (useCompactProjectStructure) {
            assertTrue(resolvePathInProject("$pathToModule/src").exists(), "src folder should exist")
            assertSamePath(resolvePathInProject("$pathToModule/src").path, URL(mainSource!!.url).path)
            assertSamePath(resolvePathInProject("$pathToModule/resources").path, URL(resourceSource!!.url).path)
            assertSamePath(resolvePathInProject("$pathToModule/test").path, URL(testSource!!.url).path)
            assertSamePath(resolvePathInProject("$pathToModule/testResources").path, URL(testResourceSource!!.url).path)

            assertFalse(resolvePathInProject("$pathToModule/src/main").exists(), "src/main folder should not exist")
            assertFalse(resolvePathInProject("$pathToModule/src/test").exists(), "src/test folder should not exist")

            // These folders are not created when using the compact structure, only the JPS source roots are registered
            assertFalse(resolvePathInProject("$pathToModule/resources").exists(), "resources folder should not exist")
            assertFalse(resolvePathInProject("$pathToModule/test").exists(), "test folder should not exist")
            assertFalse(resolvePathInProject("$pathToModule/testResources").exists(), "testResources folder should not exist")
        } else {
            assertTrue(resolvePathInProject("$pathToModule/src/main/kotlin").exists(), "src folder should exist")
            assertTrue(resolvePathInProject("$pathToModule/src/test/kotlin").exists(), "test folder should exist")
            assertSamePath(resolvePathInProject("$pathToModule/src/main/kotlin").path, URL(mainSource!!.url).path)
            assertSamePath(resolvePathInProject("$pathToModule/src/main/resources").path, URL(resourceSource!!.url).path)
            assertSamePath(resolvePathInProject("$pathToModule/src/test/kotlin").path, URL(testSource!!.url).path)
            assertSamePath(resolvePathInProject("$pathToModule/src/test/resources").path, URL(testResourceSource!!.url).path)

            assertFalse(resolvePathInProject("$pathToModule/src/main/java").exists(), "Java folder should not exist")
            assertFalse(resolvePathInProject("$pathToModule/src/test/java").exists(), "Java test folder should not exist")
            assertFalse(resolvePathInProject("$pathToModule/resources").exists(), "compact resources folder should not exist")
            assertFalse(resolvePathInProject("$pathToModule/test").exists(), "compact test folder should not exist")
            assertFalse(resolvePathInProject("$pathToModule/testResources").exists(), "compact testResources folder should not exist")
        }
    }

    // New project tests

    @Test
    fun testSimpleProject() {
        runProjectTestCase(addSampleCode = false, useCompactProjectStructure = false) {
            assertFalse(resolvePathInProject("project/src/Main.kt").exists(), "Sample file should not exist")
        }
    }

    @Test
    fun testSimpleProjectCompact() {
        runProjectTestCase(addSampleCode = false, useCompactProjectStructure = true) {
            assertFalse(resolvePathInProject("project/src/Main.kt").exists(), "Sample file should not exist")
        }
    }

    @Test
    fun testSampleCode() {
        runProjectTestCase(addSampleCode = true, useCompactProjectStructure = false) { _ ->
            val mainFile = getOutputFile("project/src/main/kotlin/Main.kt")
            assertTrue(mainFile.exists())
            val text = mainFile.readText()
            assertTrue(text.contains(ONBOARDING_TIPS_SEARCH_STR))
            assertTrue(text.contains("//TIP"))
        }
    }

    @Test
    fun testSampleCodeCompact() {
        runProjectTestCase(addSampleCode = true, useCompactProjectStructure = true) { _ ->
            val mainFile = getOutputFile("project/src/Main.kt")
            assertTrue(mainFile.exists())
            val text = mainFile.readText()
            assertTrue(text.contains(ONBOARDING_TIPS_SEARCH_STR))
            assertTrue(text.contains("//TIP"))
        }
    }

    @Test
    fun testSampleCodeRawOnboardingTips() {
        Registry.get("doc.onboarding.tips.render").withValue(false) {
            runProjectTestCase(addSampleCode = true, useCompactProjectStructure = true) { _ ->
                val mainFile = getOutputFile("project/src/Main.kt")
                assertTrue(mainFile.exists())
                val text = mainFile.readText()
                assertTrue(text.contains(ONBOARDING_TIPS_SEARCH_STR))
                assertFalse(text.contains("//TIP"))
            }
        }
    }

    // New module tests

    @Test
    fun testSimpleNewModule() {
        createProjectWithData().useProject { project ->
            project.createModuleWithData("module", "project", useCompactProjectStructure = false)
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            project.assertHasKotlinJavaRuntime()
            project.assertHasOfficialCodeStyle()
            assertCorrectContent()
            assertModules(project, "project", "module")
            project.checkKotlinSettings()

            project.modules.first { it.name == "module" }.checkCorrectSourceRoots("project/module", useCompactProjectStructure = false)
        }
    }

    @Test
    fun testSimpleNewModuleCompact() {
        createProjectWithData().useProject { project ->
            project.createModuleWithData("module", "project", useCompactProjectStructure = true)
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            project.assertHasKotlinJavaRuntime()
            project.assertHasOfficialCodeStyle()
            project.checkKotlinSettings()
            assertCorrectContent()
            assertModules(project, "project", "module")

            project.modules.first { it.name == "module" }.checkCorrectSourceRoots("project/module", useCompactProjectStructure = true)
        }
    }

    @Test
    fun testNewModuleSampleCode() {
        createProjectWithData().useProject { project ->
            project.createModuleWithData("module", "project", addSampleCode = true)
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            project.assertHasKotlinJavaRuntime()
            project.assertHasOfficialCodeStyle()
            project.checkKotlinSettings()
            assertCorrectContent()
            assertModules(project, "project", "module")
            assertTrue(resolvePathInProject("project/module/src").exists(), "src folder should exist")
        }
    }

    private fun createJavaProject(): Project {
        return wizards.createProjectFromTemplateBlocking(JAVA) { step ->
            step.baseData!!.name = "project"
        }
    }

    @Test
    fun testNewModuleNoExistingRuntime() {
        // Simple Java project without runtime
        createJavaProject().useProject { project ->
            project.assertDoesNotHaveKotlinJavaRuntime()
            project.checkKotlinSettings(expectedJvmTarget = null, expectedApiVersion = null, expectedLanguageVersion = null)
            project.createModuleWithData("module", "project")
            project.assertHasKotlinJavaRuntime()
            project.assertHasOfficialCodeStyle()
            project.checkKotlinSettings()
            assertModules(project, "project", "module")
            assertCorrectContent()
        }
    }

    private fun Library.ModifiableModel.addKotlinLibraryRoots() {
        addRoot(VfsUtil.getUrlForLibraryRoot(TestKotlinArtifacts.kotlinStdlib), OrderRootType.CLASSES)
        addRoot(VfsUtil.getUrlForLibraryRoot(TestKotlinArtifacts.kotlinStdlib), OrderRootType.SOURCES)
    }

    private fun Project.createKotlinLibrary(libraryName: String = "SomeOtherRuntimeName", addToModule: String?) {
        // addDependency calls invokeAndWait, which a background write action does not allow
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                WriteAction.run<Throwable> {
                    val libraryTable = LibraryTablesRegistrar.getInstance().getLibraryTable(this@createKotlinLibrary).modifiableModel
                    val newLibrary = libraryTable.createLibrary(libraryName)
                    libraryTable.commit()

                    newLibrary.modifiableModel.apply { addKotlinLibraryRoots() }.commit()
                    addToModule?.let {
                        modules.first { it.name == addToModule }.addDependency(newLibrary)
                    }
                }
            }
        }
    }

    @Test
    fun testAddKotlinRuntimeWithoutDependencyOnProjectLibrary() {
        createJavaProject().useProject { project ->
            project.createKotlinLibrary(addToModule = null)
            project.assertDoesNotHaveKotlinJavaRuntime()
            project.createModuleWithData("module", "project")
            project.assertHasOfficialCodeStyle()
            project.assertHasKotlinJavaRuntime()
            assertModules(project, "project", "module")
            assertCorrectContent()
        }
    }

    @Test
    fun testNewModuleSingleOtherRuntime() {
        createJavaProject().useProject { project ->
            project.createKotlinLibrary(addToModule = "project")
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            project.assertDoesNotHaveKotlinJavaRuntime()
            project.createModuleWithData("module", "project")
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            project.assertHasOfficialCodeStyle()
            project.assertDoesNotHaveKotlinJavaRuntime()
            assertModules(project, "project", "module")
            assertCorrectContent()
        }
    }

    @Test
    fun testNewModuleMultipleOtherRuntimes() {
        createJavaProject().useProject { project ->
            project.createKotlinLibrary(libraryName = "SomeOtherRuntimeName", addToModule = "project")
            project.createKotlinLibrary(libraryName = "SecondLibrary", addToModule = "project")
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            project.assertDoesNotHaveKotlinJavaRuntime()
            val dialogDisposable = Disposer.newDisposable("StdlibVersionChooserDialog")
            UiInterceptors.register(object : UiInterceptor<StdlibVersionChooserDialog>(StdlibVersionChooserDialog::class.java) {
                override fun doIntercept(dialog: StdlibVersionChooserDialog) {
                    Disposer.register(dialogDisposable, dialog.disposable)
                    val libraries = dialog.availableLibraries
                    assertEquals(2, libraries.size)
                    assertEquals(setOf("SecondLibrary", "SomeOtherRuntimeName"), libraries.map { it.value.libraryName }.toSet())
                }
            })
            try {
                project.createModuleWithData("module", "project")
                IndexingTestUtil.waitUntilIndexesAreReady(project)
                project.assertHasOfficialCodeStyle()
            } finally {
                UiInterceptors.clear()
                // DialogWrapper.dispose requires the EDT
                timeoutRunBlocking {
                    withContext(Dispatchers.EDT) {
                        Disposer.dispose(dialogDisposable)
                    }
                }
            }
        }
    }

    @Test
    fun testNewModuleExistingModuleLevelKotlinLibrary() {
        createJavaProject().useProject { project ->
            WriteAction.run<Throwable> {
                val modifiableModel = ModuleRootManager.getInstance(project.modules.first()).modifiableModel
                val moduleLibraryTable = modifiableModel.moduleLibraryTable
                val library = moduleLibraryTable.createLibrary("ModuleLevelLib")
                library.modifiableModel.apply { addKotlinLibraryRoots() }.commit()
                modifiableModel.commit()
            }
            project.assertDoesNotHaveKotlinJavaRuntime()
            project.createModuleWithData("module", "project")
            project.assertHasKotlinJavaRuntime()
            project.assertHasOfficialCodeStyle()
            assertModules(project, "project", "module")
            assertCorrectContent()
        }
    }

    @Test
    fun testKeepExistingKotlinSettings() {
        createProjectWithData().useProject { project ->
            project.updateKotlinSettings("11", "1.8", "1.7")
            project.createModuleWithData("module", "project")
            project.checkKotlinSettings("11", "1.8", "1.7")
            assertModules(project, "project", "module")
            assertCorrectContent()
        }
    }

    @Test
    fun testInheritProjectSdk() {
        createProjectWithData().useProject { project ->
            val createdModule = project.createModuleWithData("module", "project")
            assertModules(project, "project", "module")
            assertCorrectContent()
            val mainModule = project.modules.first { it.name == "project" }
            assertEquals(mySdk, ProjectRootManager.getInstance(project).projectSdk)
            assertEquals(mySdk, ModuleRootManager.getInstance(mainModule).sdk)
            assertEquals(mySdk, ModuleRootManager.getInstance(createdModule).sdk)
        }
    }

    @Test
    fun testCustomModuleSdk() {
        createProjectWithData().useProject { project ->
            val createdModule = project.createModuleWithData("module", "project", sdk = otherSdk)
            assertModules(project, "project", "module")
            assertCorrectContent()
            val mainModule = project.modules.first { it.name == "project" }
            assertEquals(mySdk, ProjectRootManager.getInstance(project).projectSdk)
            assertEquals(mySdk, ModuleRootManager.getInstance(mainModule).sdk)
            assertEquals(otherSdk, ModuleRootManager.getInstance(createdModule).sdk)
        }
    }

    @Test
    fun testKeepObsoleteCodeStyle() {
        createProjectWithData().useProject { project ->
            ProjectCodeStyleImporter.apply(project, KotlinObsoleteCodeStyle.INSTANCE)
            project.createModuleWithData("module", "project", sdk = otherSdk)
            assertModules(project, "project", "module")
            assertCorrectContent()
            project.assertHasOfficialCodeStyle(false)
            assertEquals(KotlinObsoleteStyleGuide.CODE_STYLE_ID, CodeStyle.getSettings(project).kotlinCodeStyleDefaults())
        }
    }
}