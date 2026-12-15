// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.introduce

import com.intellij.codeInsight.CodeInsightUtil
import com.intellij.codeInsight.completion.JavaCompletionUtil
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.codeInsight.template.impl.TemplateState
import com.intellij.ide.DataManager
import com.intellij.lang.LanguageRefactoringSupport
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.codeStyle.JavaCodeStyleManager
import com.intellij.psi.codeStyle.VariableKind
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.IntroduceParameterRefactoring
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.refactoring.introduce.inplace.OccurrencesChooser
import com.intellij.refactoring.introduceField.ElementToWorkOn
import com.intellij.refactoring.introduceParameter.IntroduceParameterProcessor
import com.intellij.refactoring.introduceParameter.Util
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.refactoring.util.JavaNameSuggestionUtil
import com.intellij.refactoring.util.occurrences.ExpressionOccurrenceManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.refactoring.KotlinCommonRefactoringSettings
import org.jetbrains.kotlin.idea.refactoring.introduce.extractFunction.AbstractExtractKotlinFunctionHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionOptions
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase
import org.jetbrains.kotlin.idea.test.util.findElementByCommentPrefix
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import kotlin.io.path.Path

const val DUMMY_FUN_NAME = "__dummyTestFun__"

/**
 * The action of an extraction test. It reads the directives of the main file off the EDT, and returns the refactoring.
 */
typealias ExtractionTestAction = (mainFile: PsiFile) -> ExtractionRefactoring

/**
 * The refactoring that an [ExtractionTestAction] returns. It runs on the EDT.
 */
fun interface ExtractionRefactoring {
    fun run()
}

/**
 * Introduces a variable in the main file [path] with [introduceVariableHandler], and compares the result with the expected files.
 * The `// INPLACE_VARIABLE_NAME:` directive gives the names to type in the template. See [doExtractionTest] for the files of the test.
 */
fun doIntroduceVariableTest(fixture: JavaCodeInsightTestFixture, path: String, sdk: Sdk?, introduceVariableHandler: RefactoringActionHandler) {
    doExtractionTestIfNotDisabledByFileDirective(fixture, path, sdk, isIntroduceVariableTest = true) { file ->
        TemplateManagerImpl.setTemplateTesting(fixture.testRootDisposable)

        file as KtFile
        val fileText = runReadAction { file.text }

        val kotlinIntroduceVariableHandler =
            LanguageRefactoringSupport.getInstance()
                .forLanguage(KotlinLanguage.INSTANCE).introduceVariableHandler as KotlinIntroduceVariableHandler
        kotlinIntroduceVariableHandler.occurenceReplaceChoice =
            if (InTextDirectivesUtils.isDirectiveDefined(fileText, "// REPLACE_SINGLE_OCCURRENCE")) {
                OccurrencesChooser.ReplaceChoice.NO
            } else {
                OccurrencesChooser.ReplaceChoice.ALL
            }

        KotlinCommonRefactoringSettings.getInstance().INTRODUCE_SPECIFY_TYPE_EXPLICITLY =
            InTextDirectivesUtils.isDirectiveDefined(fileText, "// SPECIFY_TYPE_EXPLICITLY")

        val inplaceVariableNames = InTextDirectivesUtils.findListWithPrefixes(fileText, "// INPLACE_VARIABLE_NAME:")
            .takeUnless { it.isEmpty() }

        ExtractionRefactoring {
            val project = fixture.project
            val editor = fixture.editor
            introduceVariableHandler.invoke(project, editor, file, DataManager.getInstance().getDataContext(editor.component))
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

            val templateState = TemplateManagerImpl.getTemplateState(editor)

            if (inplaceVariableNames != null) {
                templateState as TemplateState

                WriteCommandAction.runWriteCommandAction(project) {
                    for (inplaceVariableName in inplaceVariableNames) {
                        val range = templateState.currentVariableRange ?: error("No variable range was found")
                        templateState.editor.document.replaceString(range.startOffset, range.endOffset, inplaceVariableName)
                        templateState.nextTab()
                    }
                }
            }

            if (templateState?.isFinished == false) {
                project.executeCommand("") { templateState.gotoEnd(false) }
            }
        }
    }
}

/**
 * Extracts a function from the selection in the main file [path], and compares the result with the expected files.
 * [handlerFactory] creates the handler. It gets `true` when the file has a `// TARGET_CONTAINER:` directive,
 * and the options of the `// OPTIONS:` directive. See [doExtractionTest] for the files of the test.
 */
fun doExtractFunctionTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    sdk: Sdk?,
    handlerFactory: (acceptAllScopes: Boolean, extractionOptions: ExtractionOptions) -> AbstractExtractKotlinFunctionHandler,
) {
    doExtractionTestIfNotDisabledByFileDirective(fixture, path, sdk) { file ->
        file as KtFile
        val (explicitPreviousSibling, fileText) = runReadAction { file.findElementByCommentPrefix("// SIBLING:") to file.text }
        val expectedTargetContainers =
            InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// TARGET_CONTAINER: ")

        val extractionOptions = InTextDirectivesUtils.findListWithPrefixes(fileText, "// OPTIONS: ").let {
            if (it.isNotEmpty()) {
                @Suppress("UNCHECKED_CAST")
                val args = it.map(String::toBoolean).toTypedArray() as Array<Any?>
                ExtractionOptions::class.java.constructors.first { ctor -> ctor.parameterTypes.size == args.size }
                    .newInstance(*args) as ExtractionOptions
            } else ExtractionOptions.DEFAULT
        }

        val handler = handlerFactory(expectedTargetContainers.isNotEmpty(), extractionOptions)

        ExtractionRefactoring {
            val editor = fixture.editor
            handler.selectElements(editor, file) { elements, previousSibling ->
                handler.doInvoke(editor, file, elements, explicitPreviousSibling ?: previousSibling)
            }
        }
    }
}

/**
 * Introduces a type alias for the selection in the main file [path], and compares the result with the expected files.
 * [handlerFactory] creates the handler from the `// SIBLING:`, `// NAME:` and `// VISIBILITY:` directives.
 * See [doExtractionTest] for the files of the test.
 */
fun doIntroduceTypeAliasTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    sdk: Sdk?,
    handlerFactory: (explicitPreviousSibling: PsiElement?, aliasName: String?, aliasVisibility: KtModifierKeywordToken?) -> RefactoringActionHandler,
) {
    doExtractionTestIfNotDisabledByFileDirective(fixture, path, sdk) { file ->
        file as KtFile

        val handler = runReadAction {
            val explicitPreviousSibling = file.findElementByCommentPrefix("// SIBLING:")
            val fileText = file.text
            val aliasName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// NAME:")
            val aliasVisibility = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// VISIBILITY:")?.let {
                KtPsiFactory(fixture.project).createModifierList(it).firstChild.node.elementType as KtModifierKeywordToken
            }
            handlerFactory(explicitPreviousSibling, aliasName, aliasVisibility)
        }

        ExtractionRefactoring {
            handler.invoke(fixture.project, fixture.editor, file, null)
        }
    }
}

/**
 * Introduces a parameter for the selection in the Java main file [path], as `IntroduceParameterTest` does,
 * and compares the result with the expected files. The `// APPLY_TO_SUPER` directive selects the deepest Kotlin super method.
 * See [doExtractionTest] for the files of the test.
 *
 * @param introduce runs the refactoring that the processor is built for; a twin test gives it to another engine, with the expression and the local variable the processor is built for
 */
fun doIntroduceJavaParameterTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    sdk: Sdk?,
    introduce: (IntroduceParameterProcessor, PsiExpression?, PsiLocalVariable?) -> Unit = { processor, _, _ -> processor.run() },
) {
    // Copied from com.intellij.refactoring.IntroduceParameterTest.perform()
    doExtractionTest(fixture, path, sdk, checkAdditionalAfterdata = true) { file ->
        file as PsiJavaFile
        val applyToSuper = InTextDirectivesUtils.isDirectiveDefined(runReadAction { file.text }, "// APPLY_TO_SUPER")

        ExtractionRefactoring {
            val project = fixture.project
            val editor = fixture.editor
            var elementToWorkOn: ElementToWorkOn? = null
            ElementToWorkOn.processElementToWorkOn(
                editor,
                file,
                "Introduce parameter",
                null,
                object : ElementToWorkOn.ElementsProcessor<ElementToWorkOn> {
                    override fun accept(e: ElementToWorkOn): Boolean {
                        return true
                    }

                    override fun pass(e: ElementToWorkOn?) {
                        if (e != null) {
                            elementToWorkOn = e
                        }
                    }
                })

            val expr = elementToWorkOn!!.expression
            val localVar = elementToWorkOn!!.localVariable

            val context = expr ?: localVar
            val method = Util.getContainingMethod(context) ?: throw AssertionError("No containing method found")

            val methodToSearchFor = if (applyToSuper) method.findDeepestSuperMethods().firstNotNullOf { it as? KtLightMethod } else method

            val (initializer, occurrences) =
                if (expr == null) {
                    localVar.initializer!! to CodeInsightUtil.findReferenceExpressions(method, localVar)
                } else {
                    expr to ExpressionOccurrenceManager(expr, method, null).findExpressionOccurrences()
                }
            val type = initializer.type

            val parametersToRemove = Util.findParametersToRemove(method, methodToSearchFor, initializer, occurrences)

            val codeStyleManager = JavaCodeStyleManager.getInstance(project)
            val info = codeStyleManager.suggestUniqueVariableName(
                codeStyleManager.suggestVariableName(VariableKind.PARAMETER, localVar?.name, initializer, type),
                expr,
                true
            )
            val suggestedNames = JavaNameSuggestionUtil.appendUnresolvedExprName(
                JavaCompletionUtil.completeVariableNameForRefactoring(codeStyleManager, type, VariableKind.LOCAL_VARIABLE, info),
                initializer
            )

            val processor = IntroduceParameterProcessor(
                project,
                method,
                methodToSearchFor,
                initializer,
                expr,
                localVar,
                true,
                suggestedNames.first(),
                IntroduceVariableBase.JavaReplaceChoice.ALL,
                IntroduceParameterRefactoring.REPLACE_FIELDS_WITH_GETTERS_NONE,
                false,
                false,
                false,
                null,
                parametersToRemove
            )
            introduce(processor, expr, localVar)

            editor.selectionModel.removeSelection()
        }
    }
}

/**
 * Runs [doExtractionTest] for the main file [path], unless the `IGNORE_K2` directive on the last line of the file disables the test.
 * A disabled test does not generate a missing expected file.
 */
fun doExtractionTestIfNotDisabledByFileDirective(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    sdk: Sdk?,
    isIntroduceVariableTest: Boolean = false,
    action: ExtractionTestAction,
) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        Path(path),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) { isTestEnabled ->
        doExtractionTest(fixture, path, sdk, generateMissingFiles = isTestEnabled, isIntroduceVariableTest = isIntroduceVariableTest, action = action)
    }
}

/**
 * Configures the main file [path] and its extra files `<name>.*.kt` and `<name>.*.java` in [fixture], runs [action],
 * and checks the result with [checkExtract].
 *
 * The test sets the `kotlin.extract.function.default.name` registry key to [DUMMY_FUN_NAME].
 * The `// WITH_STDLIB` directive adds the Kotlin runtime and [sdk] to the module, and the library directives add their libraries.
 * A chooser takes the first option, or the last option when [isIntroduceVariableTest] is `true`.
 * The `// TARGET_CONTAINER:` directives must agree with the options of the last chooser.
 */
fun doExtractionTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    sdk: Sdk?,
    checkAdditionalAfterdata: Boolean = true,
    generateMissingFiles: Boolean = true,
    isIntroduceVariableTest: Boolean = false,
    action: ExtractionTestAction,
) {
    Registry.get("kotlin.extract.function.default.name").setValue(DUMMY_FUN_NAME, fixture.testRootDisposable)

    val mainFile = File(path)

    runInEdtAndWait {
        PluginTestCaseBase.addJdk(fixture.projectDisposable, IdeaTestUtil::getMockJdk18)
    }

    fixture.testDataPath = mainFile.parent

    val mainFileName = mainFile.name
    val mainFileBaseName = FileUtil.getNameWithoutExtension(mainFileName)
    val extraFiles = mainFile.parentFile.listFiles { _, name ->
        name != mainFileName && name.startsWith("$mainFileBaseName.") && (name.endsWith(".kt") || name.endsWith(".java"))
    }
    val extraFilesToPsi = extraFiles.associateBy { fixture.configureByFile(it.name) }
    val fileText = FileUtil.loadFile(mainFile, true)

    val expectedTargetContainers =
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// TARGET_CONTAINER: ")

    val module = fixture.module
    withCustomCompilerOptions(fileText, fixture.project, module) {
        val addKotlinRuntime = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// WITH_STDLIB") != null
        runInEdtAndWait {
            ConfigLibraryUtil.configureLibrariesByDirective(module, fileText)
            if (addKotlinRuntime) {
                ConfigLibraryUtil.configureKotlinRuntimeAndSdk(module, sdk!!)
            }
        }

        try {
            val actualTargetContainers = mutableListOf<String>()
            KotlinTestHelpers.registerChooserInterceptor(fixture.testRootDisposable) { options ->
                actualTargetContainers.clear()
                actualTargetContainers += options
                if (isIntroduceVariableTest) options.last() else options.first()
            }

            val extractTestFiles = ExtractTestFiles(mainFile.path, fixture.configureByFile(mainFileName), extraFilesToPsi, true)
            checkExtract(
                fixture.editor,
                extractTestFiles,
                checkAdditionalAfterdata,
                generateMissingFiles,
                action,
            )

            if (expectedTargetContainers.isNotEmpty()) {
                assertEquals(expectedTargetContainers, actualTargetContainers)
            }
        } finally {
            runInEdtAndWait {
                ConfigLibraryUtil.unconfigureLibrariesByDirective(module, fileText)

                if (addKotlinRuntime) {
                    ConfigLibraryUtil.unConfigureKotlinRuntimeAndSdk(module, sdk!!)
                }
            }
        }
    }
}

/**
 * Runs [action] for the main file of [files], and compares the main file with the `.after` file.
 * When [checkAdditionalAfterdata] is `true`, it also compares each extra file with its `.after` file.
 * A conflict or a refactoring error must agree with the `.conflicts` file. When [generateMissingFiles] is `false`,
 * a missing `.conflicts` file fails the test. A caret in the `.after` file must agree with the caret of [editor].
 * Only the refactoring of [action] runs on the EDT. The checks of its result run in a read action.
 */
fun checkExtract(
    editor: Editor,
    files: ExtractTestFiles,
    checkAdditionalAfterdata: Boolean = false,
    generateMissingFiles: Boolean = true,
    action: ExtractionTestAction,
) {
    val conflictFile = files.conflictFile
    val afterFile = files.afterFile

    fun checkConflict(e: Throwable) {
        val message = when {
            e is BaseRefactoringProcessor.ConflictsInTestsException -> {
                e.messages.sorted().joinToString(" ")
            }

            e is CommonRefactoringUtil.RefactoringErrorHintException ||
                    e is TestLoggerFactory.TestLoggerAssertionError ||
                    e is RuntimeException && e::class.java == RuntimeException::class.java -> e.message!!

            else -> throw e
        }.replace("\n", " ")

        assertEqualsToFile(conflictFile, message, generateMissingFiles)
    }

    val refactoring = try {
        action(files.mainFile)
    } catch (e: Throwable) {
        checkConflict(e)
        null
    }

    if (refactoring != null) {
        try {
            runInEdtAndWait {
                refactoring.run()
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
            }

            assert(!conflictFile.exists()) { "Conflict file $conflictFile should not exist" }
            KotlinTestUtils.assertEqualsToFile(afterFile, runReadAction { files.mainFile.text!! }) { it.removeCaret() }

            if (checkAdditionalAfterdata) {
                for ((extraPsiFile, extraFile) in files.extraFilesToPsi) {
                    val expectedFile = getAfterFile(extraFile.path, files.isFirPlugin)
                    KotlinTestUtils.assertEqualsToFile(expectedFile, runReadAction { extraPsiFile.text })
                }
            }
        } catch (e: Throwable) {
            checkConflict(e)
        }
    }

    afterFile.takeIf { it.exists() }?.let {
        val caretAndSelectionState = EditorTestUtil.extractCaretAndSelectionMarkers(DocumentImpl(it.readText()))
        if (caretAndSelectionState.hasExplicitCaret()) {
            runReadAction { EditorTestUtil.verifyCaretAndSelectionState(editor, caretAndSelectionState) }
        }
    }
}

class ExtractTestFiles(
    val mainFile: PsiFile,
    val afterFile: File,
    val conflictFile: File,
    val extraFilesToPsi: Map<PsiFile, File> = emptyMap(),
    val isFirPlugin: Boolean,
) {
    constructor(path: String, mainFile: PsiFile, extraFilesToPsi: Map<PsiFile, File> = emptyMap(), isFirPlugin: Boolean) :
            this(mainFile, getAfterFile(path, isFirPlugin), getConflictsFile(path, isFirPlugin), extraFilesToPsi, isFirPlugin)


}

private fun getConflictsFile(path: String, isFirPlugin: Boolean): File {
    if (isFirPlugin) {
        val firSpecific = File("$path.fir.conflicts")
        //if fir specific after exists, ignore k1 conflicts if any
        if (firSpecific.exists() || File("$path.fir.after").exists()) {
            return firSpecific
        }
    }
    return File("$path.conflicts")
}

private fun getAfterFile(path: String, isFirPlugin: Boolean): File {
    var file = File("$path.after")
    if (isFirPlugin) {
        val firSpecific = File("$path.fir.after")
        if (firSpecific.exists()) {
            file = firSpecific
        }
    }
    return file
}

private fun String.removeCaret(): String = replace("<caret>", "")

private fun assertEqualsToFile(expectedFile: File, actualText: String, generateMissingFiles: Boolean) {
    if (!generateMissingFiles && !expectedFile.exists()) {
        fail<Unit>("Expected data file doesn't exist: $expectedFile")
    }
    KotlinTestUtils.assertEqualsToFile(expectedFile, actualText)
}
