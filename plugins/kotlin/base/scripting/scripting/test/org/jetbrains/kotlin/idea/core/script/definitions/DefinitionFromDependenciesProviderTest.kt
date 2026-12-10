// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.definitions

import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.HeavyTestHelper
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.core.script.settings.KotlinScriptingSettings
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File
import java.io.IOException
import kotlin.io.path.pathString
import kotlin.script.experimental.annotations.KotlinScript
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration
import kotlin.time.Duration.Companion.minutes

private const val IN_JAR: String = "testData/script/templatesFromDependencies/inJar/"
private const val IN_PRODUCTION_RESOURCES: String = "testData/script/templatesFromDependencies/inProductionResources/"

@TestApplication
@TestRoot("base/scripting/scripting")
@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/base/scripting/scripting")
@TestMetadata("testData/script/templatesFromDependencies")
class DefinitionFromDependenciesProviderTest {
    // Each test creates modules with fixed names in the project directory, and some tests change the trust of the project.
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val project by projectFixture

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    private lateinit var testMethodName: String

    @BeforeEach
    fun setUp(testInfo: TestInfo) {
        testMethodName = testInfo.testMethod.get().name
    }

    private fun runTest(path: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, path)
    }

    private fun doTest(path: String) {
        val projectRoot = HeavyTestHelper.getOrCreateProjectBaseDir(project)
        val testDataDir = File(path)

        copyDirContentsTo(
            StandardFileSystems.local().findFileByPath(testDataDir.absolutePath)
                ?: error("Cannot find testdata dir at $path"),
            projectRoot
        )

        val testModules = testDataDir.listFiles { f -> f.name.startsWith("module") }
            ?.map { createTestModule(it, projectRoot) }
            .orEmpty()

        val jars = testDataDir.listFiles { f -> f.name.startsWith("jar") }
            ?.map { packJar(it) }
            .orEmpty()

        testModules.forEach { module ->
            jars.forEach { jar ->
                PsiTestUtil.addLibrary(module, jar.absolutePath)
            }
        }
        awaitDefinitions()

        val provider = DefinitionFromDependenciesProvider.getInstance(project)
        val discoveredFqns = provider.definitionClasses()
        val discoveredClasspath = provider.templateClasspath().map { it.pathString }

        val fileText = File(path, "test.kts").readText()
        val expectedNames = InTextDirectivesUtils.findListWithPrefixes(fileText, "// NAME:").sorted()
        val expectedClasspath = InTextDirectivesUtils.findListWithPrefixes(fileText, "// CLASSPATH:").sorted()

        assertEquals(expectedNames, discoveredFqns.sorted(), "Discovered template FQNs")
        assertEquals(
            expectedClasspath,
            discoveredClasspath.map { it.removeTestDirPrefix() }.sorted(),
            "Discovered classpath",
        )
    }

    /** Waits for the checks after the roots changes and for the loads that they asked for. */
    private fun awaitDefinitions() {
        timeoutRunBlocking(1.minutes) {
            withContext(Dispatchers.EDT) { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
            ScriptDefinitionProviderImpl.getInstance(project).awaitLoading()
        }
    }

    private fun String.removeTestDirPrefix(): String = substringAfterLast(PlatformTestUtil.getTestName(testMethodName, true))

    private fun createTestModule(dir: File, projectRoot: VirtualFile): Module {
        val moduleFile = dir.toPath().resolve("${testMethodName}_${dir.name}" + ModuleFileType.DOT_DEFAULT_EXTENSION)
        val newModule = WriteAction.computeAndWait<Module, RuntimeException> {
            ModuleManager.getInstance(project).newModule(moduleFile, JavaModuleType.getModuleType().id)
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        dir.listFiles()?.forEach {
            val root = VfsUtil.findFileByIoFile(it, true) ?: return@forEach
            when (it.name) {
                "src" -> PsiTestUtil.addSourceRoot(newModule, root)
                "test" -> PsiTestUtil.addSourceRoot(newModule, root, true)
                "resources" -> PsiTestUtil.addSourceRoot(newModule, root, JavaResourceRootType.RESOURCE)
                "classes" -> {
                    val outputRoot = projectRoot.findFileByRelativePath("${dir.name}/${it.name}") ?: return@forEach
                    PsiTestUtil.setCompilerOutputPath(newModule, outputRoot.url, false)
                }
            }
        }
        return newModule
    }

    private fun packJar(dir: File): File {
        val contentDir = KotlinTestUtils.tmpDirForReusableFolder("folderForLibrary-${PlatformTestUtil.getTestName(testMethodName, true)}").also {
            it.mkdirs()
        }
        VfsRootAccess.allowRootAccess(testRootDisposable, contentDir.absolutePath)
        return IoTestUtil.createTestJar(File(contentDir, "templates.jar"), dir)
    }

    private fun copyDirContentsTo(from: VirtualFile, to: VirtualFile) {
        WriteCommandAction.writeCommandAction(null).run<IOException> {
            for (file in from.children) {
                VfsUtil.copy(file, file, to)
            }
        }
    }

    @Test
    @TestMetadata("inJar")
    fun testInJar() {
        runTest("testData/script/templatesFromDependencies/inJar/")
    }

    @Test
    @TestMetadata("inProductionResources")
    fun testInProductionResources() {
        runTest(IN_PRODUCTION_RESOURCES)
    }

    @Test
    @TestMetadata("inTests")
    fun testInTests() {
        runTest("testData/script/templatesFromDependencies/inTests/")
    }

    @Test
    @TestMetadata("outsideRoots")
    fun testOutsideRoots() {
        runTest("testData/script/templatesFromDependencies/outsideRoots/")
    }

    @Test
    fun testReRunReturnsConsistentTemplates() {
        runTest("testData/script/templatesFromDependencies/inJar/")

        val provider = DefinitionFromDependenciesProvider.getInstance(project)
        val firstFqns = provider.definitionClasses()
        val firstClasspath = provider.templateClasspath()
        reloadDefinitions()
        val secondFqns = provider.definitionClasses()
        val secondClasspath = provider.templateClasspath()

        assertEquals(firstFqns, secondFqns, "Repeated discovery on unchanged project state must return equal FQNs")
        assertEquals(firstClasspath, secondClasspath, "Repeated discovery on unchanged project state must return equal classpath")
        assertFalse(firstFqns.isEmpty(), "Discovery should have found at least one template")
    }

    @Test
    fun testMarkerOriginIsRecordedForEachDiscoveredFqn() {
        runTest(IN_JAR)

        val provider = DefinitionFromDependenciesProvider.getInstance(project)

        assertEquals(listOf("MyTemplate1"), provider.definitionClasses(), "A marker-only FQN must be discovered")
        assertEquals("templates.jar", provider.markerOriginFor("MyTemplate1")?.rootName, "A marker origin must name the root that holds it")
    }

    @Test
    fun testExplicitFqnWithoutMarkerReportsNoMarkerFile() {
        runTest(IN_JAR)
        KotlinScriptingSettings.getInstance(project).update { it.copy(explicitTemplateClassNames = "com.example.Explicit") }

        val provider = DefinitionFromDependenciesProvider.getInstance(project)

        assertTrue(provider.definitionClasses().contains("com.example.Explicit"), "An explicit FQN must be included")
        assertNull(provider.markerOriginFor("com.example.Explicit"), "An explicit FQN with no marker must report no marker file")
    }

    @Test
    fun testUntrustedProjectLoadsNoTemplate() {
        KotlinScriptingSettings.getInstance(project).update { it.copy(explicitTemplateClassNames = TrustProbeScript::class.java.name) }
        awaitDefinitions()
        TrustedProjectsTestUtil.enableTrustedProjectsCheck(testRootDisposable)
        distrustProject()
        TrustProbeConfiguration.constructed = false
        val provider = DefinitionFromDependenciesProvider.getInstance(project)

        assertThat(provider.provideDefinitions(defaultJvmScriptingHostConfiguration, emptyList())).isEmpty()
        assertFalse(TrustProbeConfiguration.constructed, "An untrusted project must not construct the template configuration")

        TrustedProjects.setProjectTrusted(project, true)

        assertThat(provider.provideDefinitions(defaultJvmScriptingHostConfiguration, emptyList())).isNotEmpty()
        assertTrue(TrustProbeConfiguration.constructed, "A trusted project must construct the template configuration")
    }

    @Test
    fun testProjectTrustReloadsDefinitions() {
        runTest(IN_JAR)
        TrustedProjectsTestUtil.enableTrustedProjectsCheck(testRootDisposable)
        distrustProject()
        val provider = DefinitionFromDependenciesProvider.getInstance(project)
        val definitionsTracker = ScriptDefinitionsModificationTracker.getInstance(project)
        val definitionsCount = definitionsTracker.modificationCount

        TrustedProjects.setProjectTrusted(project, true)
        awaitDefinitions()

        assertTrue(definitionsTracker.modificationCount > definitionsCount, "The project trust must reload script definitions")
        assertEquals(listOf("MyTemplate1"), provider.definitionClasses())
    }

    @Test
    fun testFqnPresentInBothSourcesAppearsOnceAndKeepsItsMarker() {
        runTest(IN_JAR)
        KotlinScriptingSettings.getInstance(project).update { it.copy(explicitTemplateClassNames = "MyTemplate1") }

        val provider = DefinitionFromDependenciesProvider.getInstance(project)

        assertEquals(listOf("MyTemplate1"), provider.definitionClasses(), "An FQN in both sources must appear once")
        assertNotNull(
            provider.markerOriginFor("MyTemplate1"),
            "A marker is the more specific origin, so it must win over the explicit entry",
        )
    }

    @Test
    fun testExplicitAndDiscoveredClasspathsAreDeduplicated() {
        runTest(IN_JAR)

        val discovered = DefinitionFromDependenciesProvider.getInstance(project).templateClasspath().map { it.pathString }
        assertFalse(discovered.isEmpty(), "Discovery must find at least one classpath entry")

        KotlinScriptingSettings.getInstance(project).update { it.copy(explicitTemplateClasspath = discovered.joinToString("\n")) }
        val merged = DefinitionFromDependenciesProvider.getInstance(project).templateClasspath().map { it.pathString }

        assertEquals(merged.distinct(), merged, "An entry present in both sources must appear once")
        assertEquals(discovered.toSet(), merged.toSet())
    }

    @Test
    fun testSettingsUpdateBumpsModificationTracker() {
        val tracker = ScriptDefinitionsModificationTracker.getInstance(project)
        val settings = KotlinScriptingSettings.getInstance(project)

        val before = tracker.modificationCount
        settings.update { it.copy(explicitTemplateClassNames = "com.example.Foo") }
        awaitDefinitions()
        val afterChange = tracker.modificationCount
        assertTrue(
            afterChange > before,
            "ScriptDefinitionsModificationTracker must advance when settings state changes (was $before, now $afterChange)"
        )

        settings.update { it }
        val afterNoOp = tracker.modificationCount
        assertEquals(
            afterChange,
            afterNoOp,
            "Tracker must not advance when settings state is unchanged"
        )
    }

    @Test
    fun testBuildInvalidatesDiscovery() {
        runTest(IN_PRODUCTION_RESOURCES)

        val provider = DefinitionFromDependenciesProvider.getInstance(project)
        assertThat(provider.definitionClasses()).isEmpty()
        val definitionsTracker = ScriptDefinitionsModificationTracker.getInstance(project)
        val definitionsCount = definitionsTracker.modificationCount
        val templatesDirectory = HeavyTestHelper.getOrCreateProjectBaseDir(project).findFileByRelativePath("module/classes/$SCRIPT_TEMPLATE_MARKER_DIR")!!

        runWriteAction {
            templatesDirectory.createChildData(this, "MyTemplate.classname")
        }
        reloadDefinitions()

        assertTrue(definitionsTracker.modificationCount > definitionsCount, "A build that adds a marker file must reload script definitions")
        assertEquals(listOf("MyTemplate"), provider.definitionClasses())
    }

    @Test
    fun testMarkerInTestScopeLibraryIsDiscovered() {
        runTest(IN_JAR)

        val module = ModuleManager.getInstance(project).modules.single { it.name.endsWith("_module") }
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.orderEntries.filterIsInstance<LibraryOrderEntry>().forEach { it.scope = DependencyScope.TEST }
        }
        awaitDefinitions()

        val provider = DefinitionFromDependenciesProvider.getInstance(project)
        assertEquals(listOf("MyTemplate1"), provider.definitionClasses())
        assertTrue(provider.templateClasspath().any { it.pathString.endsWith("templates.jar") }, "The marker root must stay on the classpath")
    }

    @Test
    fun testTestOutputIsNotOnDefinitionClasspath() {
        runTest(IN_PRODUCTION_RESOURCES)

        val module = ModuleManager.getInstance(project).modules.single { it.name.endsWith("_module") }
        val moduleDirectory = HeavyTestHelper.getOrCreateProjectBaseDir(project).findChild("module")!!
        val (testSources, testOutput) = runWriteAction {
            moduleDirectory.createChildDirectory(this, "test") to moduleDirectory.createChildDirectory(this, "test-classes")
        }
        PsiTestUtil.addSourceRoot(module, testSources, true)
        PsiTestUtil.setCompilerOutputPath(module, testOutput.url, true)
        runWriteAction {
            moduleDirectory.findFileByRelativePath("classes/$SCRIPT_TEMPLATE_MARKER_DIR")!!.createChildData(this, "MyTemplate.classname")
        }
        reloadDefinitions()

        val classpath = DefinitionFromDependenciesProvider.getInstance(project).templateClasspath().map { it.pathString }
        assertTrue(classpath.any { it.endsWith("module/classes") }, "The production output must be on the classpath")
        assertFalse(classpath.any { it.endsWith("test-classes") }, "The test output must not be on the classpath")
    }

    @Test
    fun testClasspathGuessInDumbModeReloadsDefinitionsInSmartMode() {
        runTest(IN_JAR)
        KotlinScriptingSettings.getInstance(project).update { it.copy(explicitTemplateClassNames = "com.example.Explicit") }
        awaitDefinitions()

        val definitionsTracker = ScriptDefinitionsModificationTracker.getInstance(project)
        val definitionsCount = definitionsTracker.modificationCount
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            DefinitionFromDependenciesProvider.getInstance(project).templateClasspath()
        }
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() } }
        awaitDefinitions()

        assertTrue(definitionsTracker.modificationCount > definitionsCount, "The end of the dumb mode must reload script definitions")
    }

    @Test
    fun testDefaultProjectDoesNotQueryFileIndex() {
        val defaultProject = ProjectManager.getInstance().defaultProject
        val settings = KotlinScriptingSettings.getInstance(defaultProject)
        val initialState = settings.state
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()
        settings.update { it.copy(explicitTemplateClassNames = "com.example.Explicit") }
        try {
            LoggedErrorProcessor.executeWith<Throwable>(object : LoggedErrorProcessor() {
                override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
                    warnings += message
                    return true
                }

                override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
                    errors += message
                    return Action.NONE
                }
            }) {
                val provider = DefinitionFromDependenciesProvider(defaultProject)
                assertEquals(listOf("com.example.Explicit"), provider.definitionClasses())
                assertThat(provider.templateClasspath()).isEmpty()
            }
        }
        finally {
            settings.update { initialState }
        }

        assertThat(warnings.filter { "default project" in it }).isEmpty()
        assertThat(errors).isEmpty()
    }

    @Test
    fun testInvalidExplicitClasspathEntryIsSkipped() {
        runTest(IN_JAR)
        val discovered = DefinitionFromDependenciesProvider.getInstance(project).templateClasspath()
        KotlinScriptingSettings.getInstance(project).update { it.copy(explicitTemplateClasspath = "bad\u0000path") }

        assertEquals(discovered, DefinitionFromDependenciesProvider.getInstance(project).templateClasspath())
    }

    @Test
    fun testOutputDirectoryCreatedAfterDiscoveryIsScanned() {
        runTest(IN_PRODUCTION_RESOURCES)

        val module = ModuleManager.getInstance(project).modules.single { it.name.endsWith("_module") }
        val projectDirectory = HeavyTestHelper.getOrCreateProjectBaseDir(project)
        PsiTestUtil.setCompilerOutputPath(module, "${projectDirectory.url}/module/out", false)
        awaitDefinitions()
        val provider = DefinitionFromDependenciesProvider.getInstance(project)
        assertThat(provider.definitionClasses()).isEmpty()

        runWriteAction {
            VfsUtil.createDirectoryIfMissing(projectDirectory, "module/out/$SCRIPT_TEMPLATE_MARKER_DIR")!!.createChildData(this, "MyTemplate.classname")
        }
        reloadDefinitions()

        assertEquals(listOf("MyTemplate"), provider.definitionClasses())
    }

    /** A new project of the fixture is trusted. The project of the JUnit 3 test had no recorded trust, so it was untrusted. */
    private fun distrustProject() {
        TrustedProjects.setProjectTrusted(project, false)
        awaitDefinitions()
    }

    private fun reloadDefinitions() {
        ScriptDefinitionProviderImpl.getInstance(project).scheduleLoading()
        awaitDefinitions()
    }
}

@KotlinScript(fileExtension = "trustprobe.kts", compilationConfiguration = TrustProbeConfiguration::class)
abstract class TrustProbeScript

class TrustProbeConfiguration : ScriptCompilationConfiguration() {
    init {
        constructed = true
    }

    companion object {
        @Volatile
        var constructed: Boolean = false
    }
}
