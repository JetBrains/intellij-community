// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.run

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.heavyJavaCodeInsightFixture
import com.intellij.execution.RunManager
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.application.ApplicationConfiguration
import com.intellij.execution.configurations.RuntimeConfigurationWarning
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.PossiblyDumbAware
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.refactoring.RefactoringFactory
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.containers.addIfNotNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jdom.Element
import org.jetbrains.kotlin.asJava.toLightElements
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveOperationDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.K2MoveDeclarationsRefactoringProcessor
import org.jetbrains.kotlin.idea.run.KotlinRunConfiguration
import org.jetbrains.kotlin.idea.run.RunConfigurationTestProject
import org.jetbrains.kotlin.idea.run.RunConfigurationTestProject.Platform
import org.jetbrains.kotlin.idea.run.createConfigurationFromElement
import org.jetbrains.kotlin.idea.run.createLibraryWithLongPaths
import org.jetbrains.kotlin.idea.run.getJavaRunParameters
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

private const val RUN_PREFIX = "// RUN:"
private const val RUN_FILE_PREFIX = "// RUN_FILE:"
private const val NO_CONFIGURATION_ATTRIBUTE = "// NO_CONFIGURATION_IN_DUMB_MODE"

/**
 * Checks the Kotlin run configurations of the projects in the `run` test data directory. Each test gets a new heavy project.
 * The configurations, the producers and the refactorings run in read actions or on the EDT.
 */
@TestApplication
class K2RunConfigurationTest {
    private val fixture by heavyJavaCodeInsightFixture(TEST_DATA_DIR.slashedPath)

    private val testProject by lazy { RunConfigurationTestProject(fixture, TEST_DATA_DIR) }

    private val project get() = fixture.project

    @AfterEach
    fun tearDownProject() {
        testProject.tearDown()
    }

    @Test
    fun testDependencyModuleClasspath() {
        testProject.configureProject()
        val configuredModule = testProject.defaultConfiguredModule
        val configuredModuleWithDependency = testProject.getConfiguredModule("moduleWithDependency")

        ModuleRootModificationUtil.addDependency(configuredModuleWithDependency.module, configuredModule.module)

        val kotlinRunConfiguration = testProject.createConfigurationFromMain("some.test.main")
        kotlinRunConfiguration.setModule(configuredModuleWithDependency.module)

        val javaParameters = runReadAction { getJavaRunParameters(kotlinRunConfiguration) }

        assertTrue(javaParameters.classPath.rootDirs.contains(configuredModule.srcOutputDir))
        assertTrue(javaParameters.classPath.rootDirs.contains(configuredModuleWithDependency.srcOutputDir))
    }

    @Test
    fun testLongCommandLine(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject()
        val library = withContext(Dispatchers.EDT) { createLibraryWithLongPaths(project, fixture.testRootDisposable) }
        ModuleRootModificationUtil.addDependency(fixture.module, library)

        val kotlinRunConfiguration = testProject.createConfigurationFromMain("some.test.main")
        kotlinRunConfiguration.setModule(fixture.module)

        val javaParameters = readAction { getJavaRunParameters(kotlinRunConfiguration) }
        val commandLine = javaParameters.toCommandLine().commandLineString
        assert(commandLine.length > javaParameters.classPath.pathList.joinToString(File.pathSeparator).length) {
            "Wrong command line length: \ncommand line = $commandLine, \nclasspath = ${javaParameters.classPath.pathList.joinToString()}"
        }
    }

    @Test
    fun testClassesAndObjects(): Unit = checkClasses()

    @Test
    fun testTopLevelAndObject(): Unit = checkClasses()

    @Test
    fun testRunConfigurationProducerDumbMode(): Unit = checkClasses()

    @Test
    fun testInJsModule(): Unit = checkClasses(Platform.JavaScript)

    @Test
    fun testApplicationConfiguration(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject()

        // The check, the editor and the typing run on the EDT, as the settings check of the run configuration editor does.
        withContext(Dispatchers.EDT) {
            val manager = RunManager.getInstance(project)
            val configuration = ApplicationConfiguration("some.main()", project)
            val mainFunction = testProject.findMainFunction("some.main")
            val lightElements = mainFunction.containingKtFile.toLightElements()
            val psiClass = lightElements.single() as PsiClass
            assertEquals("MainKt", psiClass.name)
            configuration.setMainClass(psiClass)
            val settings = RunnerAndConfigurationSettingsImpl(manager as RunManagerImpl, configuration)
            settings.checkSettings(null)

            // modify file: `main` becomes `_main`, hence no main function
            val containingFile = mainFunction.containingFile
            val virtualFile = containingFile.virtualFile
            val editorTestFixture = editorTestFixture(virtualFile)
            val editor = editorTestFixture.editor
            val offset = editor.document.text.indexOf("main").takeIf { it >= 0 } ?: error("no `main` marker")
            editor.caretModel.moveToOffset(offset)
            editorTestFixture.type('_')

            FileDocumentManager.getInstance().saveDocument(editor.document)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            // recheck
            try {
                settings.checkSettings(null)
                fail<Unit>("There is no Main method in class some.MainKt")
            } catch (e: RuntimeConfigurationWarning) {
                assertEquals("Main method not found in class some.MainKt", e.message)
            }
        }
    }

    private fun editorTestFixture(virtualFile: VirtualFile): EditorTestFixture {
        val fragmentEditor = FileEditorManagerEx.getInstanceEx(project).openTextEditor(
            OpenFileDescriptor(project, virtualFile, 0), true
        ) ?: error("unable to open file")
        return EditorTestFixture(project, fragmentEditor, virtualFile)
    }

    @Test
    fun testRedirectInputPath() {
        testProject.configureProject()

        val runConfiguration1 = testProject.createConfigurationFromMain("some.main")
        runConfiguration1.inputRedirectOptions.apply {
            isRedirectInput = true
            redirectInputPath = "someFile"
        }

        val elementWrite = Element("temp")
        runConfiguration1.writeExternal(elementWrite)

        val runConfiguration2 = testProject.createConfigurationFromMain("some.main")
        runConfiguration2.readExternal(elementWrite)

        assertEquals(runConfiguration1.inputRedirectOptions.isRedirectInput, runConfiguration2.inputRedirectOptions.isRedirectInput)
        assertEquals(runConfiguration1.inputRedirectOptions.redirectInputPath, runConfiguration2.inputRedirectOptions.redirectInputPath)
    }

    @Test
    fun testIsEditableInADumbMode() {
        testProject.configureProject()

        val runConfiguration = createConfigurationFromObject("foo.Bar")

        with(runConfiguration.factory!!) {
            assertTrue(isEditableInDumbMode)
            assertTrue((this as PossiblyDumbAware).isDumbAware)
        }
    }

    @Test
    fun testUpdateOnClassRename(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject()

        val runConfiguration = createConfigurationFromObject("renameTest.Foo")

        val obj = readAction { KotlinFullClassNameIndex.get("renameTest.Foo", project, project.allScope()).single() }
        withContext(Dispatchers.EDT) {
            val rename = RefactoringFactory.getInstance(project).createRename(obj, "Bar")
            rename.run()
        }

        assertEquals("renameTest.Bar", readAction { runConfiguration.runClass })
    }

    @Test
    fun testUpdateOnPackageRename(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject()

        val runConfiguration = createConfigurationFromObject("renameTest.Foo")

        val pkg = readAction { JavaPsiFacade.getInstance(project).findPackage("renameTest") } ?: error("Package 'renameTest' not found")
        withContext(Dispatchers.EDT) {
            val rename = RefactoringFactory.getInstance(project).createRename(pkg, "afterRenameTest")
            rename.run()
        }

        assertEquals("afterRenameTest.Foo", readAction { runConfiguration.runClass })
    }

    @Test
    fun testWithModuleForJdk6() {
        checkModuleInfoName(null, Platform.Jvm(IdeaTestUtil.getMockJdk16()))
    }

    @Test
    fun testWithModuleForJdk9() {
        checkModuleInfoName("MAIN", Platform.Jvm(IdeaTestUtil.getMockJdk9()))
    }

    @Test
    fun testWithModuleForJdk9WithoutModuleInfo() {
        checkModuleInfoName(null, Platform.Jvm(IdeaTestUtil.getMockJdk9()))
    }

    @Test
    fun testMoveTopLevelMainFunction(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val oldPackageName = "foo"
        val facadeName = "MainFunctionKt"
        val newPackageName = "bar"
        val expectedFqNameBefore = "$oldPackageName.$facadeName"
        val expectedFqNameAfter = "$newPackageName.$facadeName"

        testProject.configureProject()
        val configuredModule = testProject.defaultConfiguredModule
        val kotlinRunConfiguration = testProject.createConfigurationFromMain("$oldPackageName.main", save = true)

        val javaParametersBefore = readAction { getJavaRunParameters(kotlinRunConfiguration) }
        val fqNameBefore = javaParametersBefore.mainClass
        assert(fqNameBefore == expectedFqNameBefore) {
            "The main class in the run configuration before the move should've been '$expectedFqNameBefore', but it was: '$fqNameBefore'"
        }

        val (moveDescriptor, targetFileName) = readAction {
            val mainFunction = testProject.findMainFunction("$oldPackageName.main")
            val targetFileName = mainFunction.containingFile.name

            K2MoveOperationDescriptor.Declarations(
                project = project,
                declarations = listOf(mainFunction),
                baseDir = configuredModule.srcDir?.toPsiDirectory(project) ?: error("Module source directory not found"),
                fileName = targetFileName,
                pkgName = FqName(newPackageName),
                searchForText = false,
                searchReferences = true,
                searchInComments = false,
                mppDeclarations = false,
                isMoveToExplicitPackage = false,
                dirStructureMatchesPkg = true
            ) to targetFileName
        }

        withContext(Dispatchers.EDT) {
            K2MoveDeclarationsRefactoringProcessor(moveDescriptor).run()
        }

        assert(configuredModule.srcDir?.findFileByRelativePath("$newPackageName/$targetFileName") != null) {
            "Move was not successful"
        }

        val mainClassAfter = readAction { getJavaRunParameters(kotlinRunConfiguration) }.mainClass
        assert(mainClassAfter == expectedFqNameAfter) {
            "The main class in the run configuration after the move should've been '$expectedFqNameAfter', but it was: '$mainClassAfter'"
        }
    }

    private fun checkModuleInfoName(moduleName: String?, platform: Platform) {
        testProject.configureProject(platform)

        val configuration = testProject.createConfigurationFromMain("some.main")
        val javaParameters = runReadAction { getJavaRunParameters(configuration) }
        assertEquals(moduleName, javaParameters.moduleName)
    }

    /**
     * Compares the run classes of the declarations with the `// RUN:` and `// RUN_FILE:` comments of `test.kt` with the run configurations.
     * A declaration with `// NO_CONFIGURATION_IN_DUMB_MODE` must have no run configuration in the dumb mode.
     * The PSI walk runs on the EDT, because the dumb mode check of a declaration starts the dumb mode in the walk.
     */
    private fun checkClasses(platform: Platform = Platform.Jvm()): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        testProject.configureProject(platform)
        val srcDir = testProject.defaultConfiguredModule.srcDir ?: error("Module doesn't have a production source set")

        withContext(Dispatchers.EDT) {
            val expectedClasses = ArrayList<String>()
            val actualClasses = ArrayList<String>()
            var expectedFileRun: String? = null

            val fileName = "test.kt"
            val testKtVirtualFile = srcDir.findFileByRelativePath(fileName) ?: error("Can't find VirtualFile for $fileName")
            val testFile = PsiManager.getInstance(project).findFile(testKtVirtualFile) ?: error("Can't find PSI for $fileName")

            val visitor = object : KtTreeVisitorVoid() {
                override fun visitComment(comment: PsiComment) {
                    val declaration = comment.getStrictParentOfType<KtNamedDeclaration>()
                    val text = comment.text ?: return
                    when {
                        text.startsWith(RUN_PREFIX) -> {
                            val expectedClass = text.substring(RUN_PREFIX.length).trim()
                            if (expectedClass.isNotEmpty()) expectedClasses.add(expectedClass)
                            check(declaration != null)

                            val actualClass = getKotlinRunConfiguration(declaration)?.runClass
                            actualClasses.addIfNotNull(actualClass)

                            // TODO: KTIJ-33073 the result of `getKotlinRunConfiguration` is cached and reused in `getKotlinRunConfigurationInDumbMode`,
                            // so effectively this check is useless. To properly check the dumb mode the test should either drop caches between such invocations
                            // or check them separately and only in the dumb mode
                            //val actualClassInDumbMode = getKotlinRunConfigurationInDumbMode(declaration, platform)?.runClass
                            //actualClassesInDumb.addIfNotNull(actualClassInDumbMode)
                        }
                        text.startsWith(NO_CONFIGURATION_ATTRIBUTE) -> {
                            check(declaration != null)
                            assertNull(getKotlinRunConfigurationInDumbMode(declaration, platform))
                        }
                        text.startsWith(RUN_FILE_PREFIX) -> {
                            val fileRun = text.substring(RUN_FILE_PREFIX.length).trim()
                            if (fileRun.isNotEmpty()) {
                                check(expectedFileRun == null) { "The only one `$RUN_FILE_PREFIX` should be declared: `$expectedFileRun`, but `$fileRun`" }
                                expectedFileRun = fileRun
                            }
                        }
                    }
                }
            }

            testFile.accept(visitor)
            assertEquals(expectedClasses, actualClasses)
            //assertEquals(expectedClasses, actualClassesInDumb)
            expectedFileRun?.let {
                val actualFileRun = getKotlinRunConfiguration(testFile)?.runClass

                assertEquals(it, actualFileRun)
            }
        }
    }

    private fun getKotlinRunConfigurationInDumbMode(psiElement: PsiElement, platform: Platform): KotlinRunConfiguration? {
        if (platform == Platform.JavaScript) return null

        return DumbModeTestUtils.computeInDumbModeSynchronously(project) {
            val runConfiguration = getKotlinRunConfiguration(psiElement)

            runConfiguration
        }
    }

    private fun getKotlinRunConfiguration(psiElement: PsiElement): KotlinRunConfiguration? {
        val context = ConfigurationContext(psiElement)
        return context.configuration?.configuration as? KotlinRunConfiguration
    }

    private fun createConfigurationFromObject(@Suppress("SameParameterValue") objectFqn: String): KotlinRunConfiguration = runReadAction {
        val obj = KotlinFullClassNameIndex.get(objectFqn, project, project.allScope()).single()
        val mainFunction = obj.declarations.single { it is KtFunction && it.getName() == "main" }
        createConfigurationFromElement(mainFunction, true) as KotlinRunConfiguration
    }

    private companion object {
        val TEST_DATA_DIR: File = IDEA_TEST_DATA_DIR.resolve("run")
    }
}
