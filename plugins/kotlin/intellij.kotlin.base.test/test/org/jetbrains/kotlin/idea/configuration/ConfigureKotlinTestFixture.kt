// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.configuration

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.openapi.vfs.refreshAndFindVirtualDirectory
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.io.createParentDirectories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCommonCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.configuration.ui.KOTLIN_LANGUAGE_VERSION_CONFIGURED_PROPERTY_NAME
import org.jetbrains.kotlin.idea.core.KotlinPluginDisposable
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase.addJdk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.io.path.copyTo
import kotlin.time.Duration.Companion.minutes

/**
 * Opens the test data project `configuration/<name>` of [IDEA_TEST_DATA_DIR] for one test.
 * The name is the test name without the `test` prefix and up to the first `_`.
 * Declare the fixture as an instance field.
 *
 * Before the open, the fixture registers [KotlinSdkType] and the mock JDKs 1.6, 1.8 and 9.
 * After the open, each module gets a mock JDK 1.8, and the fixture waits for the indexes and the Kotlin compiler settings.
 *
 * When [copyToTempDir] is `false`, the test opens the test data directory in place.
 * When it is `true`, the test opens a copy in a temp directory.
 * For a test whose name contains `latestRuntime` or ends with `WithStdlib`, the copy gets `lib/kotlin-stdlib.jar`.
 */
@TestOnly
fun configureKotlinTestFixture(copyToTempDir: Boolean): TestFixture<ConfigureKotlinTestFixture> =
    testFixture("configureKotlinTestFixture") { context ->
        val testMethodName = context.extensionContext.requiredTestMethod.name
        configureKotlinSdksFixture().init()
        val projectPath = configureKotlinProjectPathFixture(testMethodName, copyToTempDir).init()
        val openProjectTask = OpenProjectTask.build().withProjectName(FileUtil.sanitizeFileName(testMethodName, false))
        val project = projectFixture(testFixture { initialized(projectPath) {} }, openProjectTask).init()

        edtWriteAction {
            ProjectRootManagerEx.getInstanceEx(project).mergeRootsChangesDuring {
                val jdk = IdeaTestUtil.createMockJdk("1.8", IdeaTestUtil.getMockJdk18Path().path)
                ProjectJdkTable.getInstance().addJdk(jdk, project)
                for (module in ModuleManager.getInstance(project).modules) {
                    ModuleRootModificationUtil.setModuleSdk(module, jdk)
                }
            }
        }
        LightPlatformTestCase.clearUncommittedDocuments(project)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        waitForKotlinSettingsConfiguration(project)

        initialized(ConfigureKotlinTestFixture(project)) {}
    }

private fun configureKotlinSdksFixture(): TestFixture<Unit> = testFixture("configureKotlinSdksFixture") {
    val disposable = Disposer.newDisposable("configureKotlinSdksFixture")
    KotlinSdkType.setUpIfNeeded(disposable)
    edtWriteAction {
        addJdk(disposable, IdeaTestUtil::getMockJdk16)
        addJdk(disposable, IdeaTestUtil::getMockJdk18)
        addJdk(disposable, IdeaTestUtil::getMockJdk9)
    }
    initialized(Unit) {
        edtWriteAction {
            Disposer.dispose(disposable)
        }
    }
}

private fun configureKotlinProjectPathFixture(testMethodName: String, copyToTempDir: Boolean): TestFixture<Path> =
    testFixture("configureKotlinProjectPathFixture") {
        val testName = PlatformTestUtil.getTestName(testMethodName, true)
        val projectName = testName.substringBefore("_")
        val originalDir = IDEA_TEST_DATA_DIR.resolve("configuration").resolve(projectName)
        val disposable = Disposer.newDisposable("configureKotlinProjectPathFixture")
        val projectRoot = if (copyToTempDir) {
            KotlinTestUtils.tmpDirForReusableFolder("configure_$projectName").also { copyProject(originalDir, it, testName) }
        } else {
            originalDir
        }
        if (copyToTempDir) {
            VfsRootAccess.allowRootAccess(disposable, projectRoot.path)
        }
        val projectFile = projectRoot.resolve("projectFile.ipr")
        initialized((if (projectFile.exists()) projectFile else projectRoot).toPath()) {
            Disposer.dispose(disposable)
        }
    }

private fun copyProject(originalDir: File, projectRoot: File, testName: String) {
    originalDir.copyRecursively(projectRoot)
    val lowercaseTestName = testName.lowercase(Locale.getDefault())
    if (lowercaseTestName.contains("latestruntime") || lowercaseTestName.endsWith("withstdlib")) {
        val stdlibPath = "lib/kotlin-stdlib.jar"
        val originalPath = originalDir.resolve(stdlibPath)
        if (Files.exists(originalPath.toPath())) error(originalPath)
        TestKotlinArtifacts.kotlinStdlib.copyTo(projectRoot.toPath().resolve(stdlibPath).createParentDirectories(), overwrite = true)
    }
    VfsUtil.markDirtyAndRefresh(false, true, true, projectRoot.toPath().refreshAndFindVirtualDirectory())
    FileBasedIndex.getInstance().invalidateCaches()
}

/**
 * Waits until the Kotlin compiler settings are initialized. A coroutine updates the settings, so it can take several EDT events.
 */
private suspend fun waitForKotlinSettingsConfiguration(project: Project) {
    KotlinCommonCompilerArgumentsHolder.getInstance(project)
    val propertiesComponent = PropertiesComponent.getInstance(project)
    for (i in 1..5) {
        if (propertiesComponent.isValueSet(KOTLIN_LANGUAGE_VERSION_CONFIGURED_PROPERTY_NAME)) break
        delay(100)
    }
    assertTrue(propertiesComponent.isValueSet(KOTLIN_LANGUAGE_VERSION_CONFIGURED_PROPERTY_NAME))
}

/**
 * The project of [configureKotlinTestFixture] and the checks of the Kotlin configurators on it.
 */
@TestOnly
class ConfigureKotlinTestFixture internal constructor(val project: Project) {
    val modules: Array<Module>
        get() = ModuleManager.getInstance(project).modules

    /**
     * The first module of the project.
     */
    val module: Module = modules.first()

    private val coroutineScope
        get() = KotlinPluginDisposable.getInstance(project).coroutineScope

    val jvmConfigurator: KotlinJavaModuleConfigurator by lazy { KotlinJavaModuleConfigurator(coroutineScope) }

    val jsConfigurator: KotlinJsModuleConfigurator by lazy { KotlinJsModuleConfigurator(coroutineScope) }

    fun doTestConfigureModulesWithNonDefaultSetup(configurator: KotlinWithLibraryConfigurator<*>) {
        modules.forEach { assertNotConfigured(it, configurator) }
        timeoutRunBlocking {
            withContext(Dispatchers.EDT) {
                configurator.configure(project, emptyList())
            }
        }
        waitConfiguredAndIndexed()
        modules.forEach { assertProperlyConfigured(it, configurator) }
    }

    fun waitConfiguredAndIndexed() {
        timeoutRunBlocking(1.minutes) {
            coroutineScope.coroutineContext.job.children.toList().joinAll()
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    fun doTestSingleJvmModule() {
        doTestSingleModule(jvmConfigurator)
    }

    fun doTestSingleJsModule() {
        doTestSingleModule(jsConfigurator)
    }

    private fun doTestSingleModule(configurator: KotlinWithLibraryConfigurator<*>) {
        assertNotConfigured(module, configurator)
        configure(module, configurator)
        assertProperlyConfigured(module, configurator)
    }

    fun assertProperlyConfigured(module: Module, configurator: KotlinWithLibraryConfigurator<*>) {
        assertConfigured(module, configurator)
        assertNotConfigured(module, getOppositeConfigurator(configurator))
    }

    fun assertNotConfigured(module: Module, configurator: KotlinWithLibraryConfigurator<*>) {
        assertFalse(
            configurator.isConfigured(module),
            String.format("Module %s should not be configured as %s Module", module.name, configurator.presentableText),
        )
    }

    fun assertConfigured(module: Module, configurator: KotlinWithLibraryConfigurator<*>) {
        assertTrue(
            configurator.isConfigured(module),
            String.format("Module %s should be configured with configurator '%s'", module.name, configurator.presentableText),
        )
    }

    fun configure(module: Module, configurator: KotlinProjectConfigurator) {
        if (configurator is KotlinJavaModuleConfigurator) {
            configure(listOf(module), configurator as KotlinWithLibraryConfigurator<*>)
        }

        if (configurator is KotlinJsModuleConfigurator) {
            configure(listOf(module), configurator as KotlinWithLibraryConfigurator<*>)
        }
    }

    private fun configure(modules: List<Module>, configurator: KotlinWithLibraryConfigurator<*>) {
        val project = modules.first().project
        val collector = NotificationMessageCollector.create(project)

        configurator.getOrCreateKotlinLibrary(project, collector)
        val writeActions = ArrayList<() -> Unit>()
        for (module in modules) {
            ReadAction.nonBlocking {
                configurator.configureModule(module, collector, writeActions)
            }.submit(AppExecutorUtil.getAppExecutorService()).get(5, TimeUnit.MINUTES)
        }
        ApplicationManager.getApplication().runWriteAction {
            writeActions.forEach { writeAction ->
                writeAction.invoke()
            }
        }
        waitConfiguredAndIndexed()
        collector.showNotification()
    }

    private fun getOppositeConfigurator(configurator: KotlinWithLibraryConfigurator<*>): KotlinWithLibraryConfigurator<*> {
        if (configurator === jvmConfigurator) return jsConfigurator
        if (configurator === jsConfigurator) return jvmConfigurator

        throw IllegalArgumentException("Only JS_CONFIGURATOR and JAVA_CONFIGURATOR are supported")
    }
}
