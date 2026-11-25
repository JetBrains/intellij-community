// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.google.gson.JsonObject
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.base.util.module
import org.jetbrains.kotlin.idea.codeinsight.utils.findExistingEditor
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveOperationDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveModel
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveTargetModel
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.refactoring.move.withConfiguredRuntime
import org.jetbrains.kotlin.idea.refactoring.runRefactoringTest
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.jetbrains.kotlin.idea.util.sourceRoot
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import java.io.File

/**
 * This test is **NOT** auto-generated to allow move model configuration with move descriptor checks after conversion.
 * Most of the other generated tests set up descriptors from the test data directly, which doesn't allow checking the conversion.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/refactorings/kotlin.refactorings.tests.k2")
@TestRoot("refactorings/kotlin.refactorings.tests.k2")
@TestMetadata("testData/refactoring/moveDescriptors")
class K2CheckDescriptorMultiModuleMoveTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    private val project: Project
        get() = fixture.project

    @Test
    @TestMetadata("moveExpectProperty")
    @Throws(Exception::class)
    fun testMoveExpectProperty() {
        doTest(
            "moveExpectProperty/moveExpectProperty.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = { moveOperationDescriptor -> checkNoMoveOutsideSourceRoot(moveOperationDescriptor) },
        )
    }

    @Test
    @TestMetadata("moveActualFunction")
    @Throws(Exception::class)
    fun testMoveActualFunction() {
        doTest(
            "moveActualFunction/moveActualFunction.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = { moveOperationDescriptor -> checkNoMoveOutsideSourceRoot(moveOperationDescriptor) },
        )
    }

    @Test
    @TestMetadata("moveActualAndRegularFunctionConventionalSourceSetNames")
    @Throws(Exception::class)
    fun testMoveActualAndRegularFunctionConventionalSourceSetNames() {
        doTest(
            "moveActualAndRegularFunctionConventionalSourceSetNames/moveActualAndRegularFunctionConventionalSourceSetNames.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
                setTargetFile(moveModel, "target.kt")
            },
            checkMoveDescriptor = { moveOperationDescriptor -> checkNoMoveOutsideSourceRoot(moveOperationDescriptor) },
        )
    }

    @Test
    @TestMetadata("moveActualClass")
    @Throws(Exception::class)
    fun testMoveActualClass() {
        doTest(
            "moveActualClass/moveActualClass.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = { moveOperationDescriptor -> checkNoMoveOutsideSourceRoot(moveOperationDescriptor) },
        )
    }

    @Test
    @TestMetadata("moveExpectFunctionToExistingPackage")
    @Throws(Exception::class)
    fun testMoveExpectFunctionToExistingPackage() {
        doTest(
            "moveExpectFunctionToExistingPackage/moveExpectFunctionToExistingPackage.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setExistingTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = { moveOperationDescriptor -> checkNoMoveOutsideSourceRoot(moveOperationDescriptor) },
        )
    }

    @Test
    @TestMetadata("moveTheOnlyDeclarationInFile")
    @Throws(Exception::class)
    fun testMoveTheOnlyDeclarationInFile() {
        doTest(
            "moveTheOnlyDeclarationInFile/moveTheOnlyDeclarationInFile.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = {
                assert(isFileMove(it)) { "File move was expected, but found ${it::class.java.canonicalName}" }
            },
        )
    }

    @Test
    @TestMetadata("moveTheOnlyDeclarationInFileChangeFileName")
    @Throws(Exception::class)
    fun testMoveTheOnlyDeclarationInFileChangeFileName() {
        doTest(
            "moveTheOnlyDeclarationInFileChangeFileName/moveTheOnlyDeclarationInFileChangeFileName.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
                setTargetFile(moveModel, "CustomName.kt")
            },
            checkMoveDescriptor = {
                assert(isFileMove(it)) { "File move was expected, but found ${it::class.java.canonicalName}" }
            },
        )
    }

    @Test
    @TestMetadata("moveTheOnlyDeclarationInFileToExistingPackageChangeFileName")
    @Throws(Exception::class)
    fun testMoveTheOnlyDeclarationInFileToExistingPackageChangeFileName() {
        doTest(
            "moveTheOnlyDeclarationInFileToExistingPackageChangeFileName/moveTheOnlyDeclarationInFileToExistingPackageChangeFileName.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
                setTargetFile(moveModel, "CustomName.kt")
            },
            checkMoveDescriptor = {
                assert(isFileMove(it)) { "File move was expected, but found ${it::class.java.canonicalName}" }
            },
        )
    }

    @Test
    @TestMetadata("moveTheOnlyDeclarationInFileWithKmpEnabled")
    @Throws(Exception::class)
    fun testMoveTheOnlyDeclarationInFileWithKmpEnabled() {
        doTest(
            "moveTheOnlyDeclarationInFileWithKmpEnabled/moveTheOnlyDeclarationInFileWithKmpEnabled.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, true, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = {
                assert(!isFileMove(it)) { "File move should not be done with KMP setting enabled" }
            },
        )
    }

    @Test
    @TestMetadata("moveTheOnlyDeclarationToExistingFile")
    @Throws(Exception::class)
    fun testMoveTheOnlyDeclarationToExistingFile() {
        doTest(
            "moveTheOnlyDeclarationToExistingFile/moveTheOnlyDeclarationToExistingFile.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setExistingTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = {
                assert(!isFileMove(it)) { "File move should not be done when the target file exists" }
            },
        )
    }

    @Test
    @TestMetadata("moveOneOfTwoDeclarationsInFile")
    @Throws(Exception::class)
    fun testMoveOneOfTwoDeclarationsInFile() {
        doTest(
            "moveOneOfTwoDeclarationsInFile/moveOneOfTwoDeclarationsInFile.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = {
                assert(!isFileMove(it)) { "Unexpected file move" }
            },
        )
    }

    @Test
    @TestMetadata("moveTwoOfTwoDeclarationsInFile")
    @Throws(Exception::class)
    fun testMoveTwoOfTwoDeclarationsInFile() {
        doTest(
            "moveTwoOfTwoDeclarationsInFile/moveTwoOfTwoDeclarationsInFile.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = {
                assert(isFileMove(it)) { "File move was expected, but found ${it::class.java.canonicalName}" }
            },
        )
    }

    @Test
    @TestMetadata("moveClassWithCopyrightHeader")
    @Throws(Exception::class)
    fun testMoveClassWithCopyrightHeader() {
        doTest(
            "moveClassWithCopyrightHeader/moveClassWithCopyrightHeader.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
            },
            checkMoveDescriptor = {
                assert(isFileMove(it)) { "File move was expected, but found ${it::class.java.canonicalName}" }
            },
        )
    }

    @Test
    @TestMetadata("moveDeclarationsAsFileRefsInJava")
    @Throws(Exception::class)
    fun testMoveDeclarationsAsFileRefsInJava() {
        doTest(
            "moveDeclarationsAsFileRefsInJava/moveDeclarationsAsFileRefsInJava.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
                setTargetFile(moveModel, "CustomName.kt")
            },
            checkMoveDescriptor = {
                assert(isFileMove(it)) { "File move was expected, but found ${it::class.java.canonicalName}" }
            },
        )
    }

    @Test
    @TestMetadata("moveAllDeclarationsWithFileLevelAnnotation")
    @Throws(Exception::class)
    fun testMoveAllDeclarationsWithFileLevelAnnotation() {
        doTest(
            "moveAllDeclarationsWithFileLevelAnnotation/moveAllDeclarationsWithFileLevelAnnotation.test",
            configureMoveModel = { moveModel ->
                setAllMoveSettingsOn(moveModel)
                setMoveModelSetting(moveModel.mppDeclarations, false, fixture.heavyFixture.testRootDisposable)
                setNewTargetPackageInSameRoot(moveModel, FqName("bar"))
                setTargetFile(moveModel, "declarations.kt")
            },
            checkMoveDescriptor = {
                assert(isFileMove(it)) { "File move was expected, but found ${it::class.java.canonicalName}" }
            },
        )
    }

    /**
     * Runs the move test of the JSON configuration file [path] in the `moveDescriptors` test data, in [withConfiguredRuntime].
     * The action creates the move model, lets [configureMoveModel] change it, checks the descriptor with [checkMoveDescriptor],
     * and runs the processor. The action runs on the EDT, because the event dispatch after the processor continues its work there.
     */
    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun doTest(path: String, configureMoveModel: (K2MoveModel) -> Unit, checkMoveDescriptor: (K2MoveOperationDescriptor<*>) -> Unit) {
        val testDataPath = KotlinRoot.DIR.resolve("refactorings/kotlin.refactorings.tests.k2/testData/moveDescriptors").resolve(path).path
        val config = loadTestConfiguration(File(testDataPath))
        fixture.doTest(File(testDataPath).parent) { rootDir, _ ->
            withConfiguredRuntime(fixture, config) {
                runRefactoringTest(testDataPath, config, rootDir, project, object : KotlinMoveRefactoringAction {
                    override fun runRefactoring(
                        rootDir: VirtualFile,
                        mainFile: PsiFile,
                        elementsAtCaret: List<PsiElement>,
                        config: JsonObject
                    ) {
                        runInEdtAndWait {
                            allowAnalysisOnEdt {
                                val firstElementAtCaret = elementsAtCaret.first()
                                val editor = firstElementAtCaret.findExistingEditor()
                                val moveModel = K2MoveModel.create(elementsAtCaret.toTypedArray<PsiElement>(), null, editor)
                                    ?: error("Failed to create move model")
                                configureMoveModel(moveModel)
                                val descriptor = moveModel.toDescriptor()
                                checkMoveDescriptor(descriptor)
                                descriptor.refactoringProcessor().run()
                                PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
                                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                            }
                        }
                    }
                })
            }
        }
    }

    /**
     * Set the package and reset the target directory to the source root in the move model.
     * Mimics the UI dialog behavior when a non-existent package is selected.
     */
    private fun setNewTargetPackageInSameRoot(moveModel: K2MoveModel, packageFqName: FqName) {
        val moveTargetModel = moveModel.target
        val targetModel = moveTargetModel as? K2MoveTargetModel.SourceDirectoryChooser
            ?: error("A move target with selectable directory is expected")
        targetModel.pkgName = packageFqName
        targetModel.directory = targetModel.directory.sourceRoot?.toPsiDirectory(project)
            ?: error("Can't find source root for module ${targetModel.directory.module?.name}")
    }

    /**
     * Set the package and the target directory in the move model.
     * The physical directory should exist for the package, otherwise [setNewTargetPackageInSameRoot] should be used.
     */
    private fun setExistingTargetPackageInSameRoot(moveModel: K2MoveModel, packageFqName: FqName) {
        val moveTargetModel = moveModel.target
        val targetModel = moveTargetModel as? K2MoveTargetModel.SourceDirectoryChooser
            ?: error("A move target with selectable directory is expected")
        targetModel.pkgName = packageFqName
        val sourceRootDir = targetModel.directory.sourceRoot?.toPsiDirectory(project) ?: error("Can't find source root")
        val packageSubdirectory = packageFqName.pathSegments().fold(sourceRootDir) { dir, segment ->
            dir.findSubdirectory(packageFqName.asString())
                ?: error("'$segment' doesn't exist in '${dir.name}'. " +
                                 "The directories should exist for the package '${packageFqName.asString()}' " +
                                 "in the source root ${sourceRootDir.virtualFile.path}.'")
        }
        targetModel.directory = packageSubdirectory
    }

    /**
     * Imitates target file change through the file chooser.
     */
    private fun setTargetFile(moveModel: K2MoveModel, fileName: String) {
        val moveTarget = moveModel.target
        if (moveTarget !is K2MoveTargetModel.FileChooser)
            throw AssertionError("Unexpected move target model: ${moveTarget::class.simpleName}")
        moveTarget.fileName = fileName
    }

    private fun checkNoMoveOutsideSourceRoot(moveOperationDescriptor: K2MoveOperationDescriptor<*>) {
        moveOperationDescriptor.moveDescriptors.forEach { descriptor ->
            descriptor.source.elements.forEach { element ->
                val elementSourceDir = element.containingFile.sourceRoot ?: error("Can't find source root for element")
                val targetRoot = descriptor.target.baseDirectory.sourceRoot ?: error("Can't find source root for target")
                assert(elementSourceDir == targetRoot) {
                    """Element was unexpectedly moved outside of its source root:
                            |${element.text}
                            |Element root: ${elementSourceDir.path}
                            |Target root: ${targetRoot.path}
                            |""".trimMargin()
                }
            }
        }
    }

    /**
     * Checks whether the move descriptor is a file move.
     */
    private fun isFileMove(moveOperationDescriptor: K2MoveOperationDescriptor<*>): Boolean =
        moveOperationDescriptor.moveDescriptors.singleOrNull { it is K2MoveDescriptor.Files } != null

    private fun setAllMoveSettingsOn(moveModel: K2MoveModel) {
        setMoveModelSetting(moveModel.mppDeclarations, true, fixture.heavyFixture.testRootDisposable)
        setMoveModelSetting(moveModel.searchReferences, true, fixture.heavyFixture.testRootDisposable)
        setMoveModelSetting(moveModel.searchInComments, true, fixture.heavyFixture.testRootDisposable)
        setMoveModelSetting(moveModel.searchForText, true, fixture.heavyFixture.testRootDisposable)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}
