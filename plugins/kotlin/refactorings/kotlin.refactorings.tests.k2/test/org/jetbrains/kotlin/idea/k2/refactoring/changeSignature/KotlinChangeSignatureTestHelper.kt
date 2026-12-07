// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.TargetElementUtil.ELEMENT_NAME_ACCEPTED
import com.intellij.codeInsight.TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
import com.intellij.lang.LanguageRefactoringSupport
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementFactory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException.withIgnoredConflicts
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.changeSignature.ChangeSignatureProcessor
import com.intellij.refactoring.changeSignature.ParameterInfoImpl
import com.intellij.refactoring.util.CanonicalTypes
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.VisibilityUtil
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.asJava.getRepresentativeLightMethod
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.codeinsight.utils.AddQualifiersUtil
import org.jetbrains.kotlin.idea.k2.refactoring.checkSuperMethods
import org.jetbrains.kotlin.idea.test.Diagnostic
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import kotlin.reflect.KClass

/**
 * Runs the K2 change signature tests on [fixture]. Create one helper for each test.
 * [testName] is the name of the test method without the `test` prefix.
 *
 * A test configures the files `<testName>Before.kt`, `<testName>Before.1.java` and so on from [testDataDirectory].
 * It compares each file with its `After.k2` file, or with its `After` file when no `After.k2` file exists.
 * A test file with the `// IGNORE_K2` directive must fail.
 *
 * The search of the target, the configuration of the change info and the processor run in one EDT block.
 * The comparisons and the diagnostics run off the EDT.
 */
class KotlinChangeSignatureTestHelper(private val fixture: JavaCodeInsightTestFixture, private val testName: String) {
    val testDataDirectory: File = KotlinRoot.DIR.resolve("refactorings/kotlin.refactorings.tests.k2/testData/changeSignature")

    private val project get() = fixture.project
    private val editor get() = fixture.editor
    private val file get() = fixture.file

    private lateinit var files: List<String>
    private lateinit var psiFiles: Array<PsiFile>

    init {
        fixture.testDataPath = testDataDirectory.slashedPath
    }

    /** Returns [testName], with a lower-case first letter when [lowercaseFirstLetter] is true. */
    fun getTestName(lowercaseFirstLetter: Boolean): String =
        if (lowercaseFirstLetter) StringUtil.decapitalize(testName) else testName

    fun findCallers(method: PsiMethod): LinkedHashSet<PsiMethod> {
        val callers = LinkedHashSet<PsiMethod>()

        ActionUtil.underModalProgress(project, "Find method callers..." ) {
            val references = (method.getRepresentativeLightMethod()
                ?.let { MethodReferencesSearch.search(it, it.getUseScope(), true) }
                ?: ReferencesSearch.search(method, method.getUseScope()))

            references.asIterable().forEach { ref ->
                val element = ref.element
                val caller = PsiTreeUtil.getParentOfType(element, PsiMethod::class.java, false)?.let { listOf(it) }
                    ?: PsiTreeUtil.getParentOfType(element, KtDeclaration::class.java, false)?.toLightMethods()
                if (caller != null) {
                    callers.addAll(caller)
                }
            }
        }

        return callers
    }

    fun configureFiles() {
        val fileList = mutableListOf<String>()
        var i = 0
        indexLoop@ while (true) {
            for (extension in EXTENSIONS) {
                val extraFileName = testName + "Before" + (if (i > 0) ".$i" else "") + extension
                val extraFile = File(testDataDirectory, extraFileName)
                if (extraFile.exists()) {
                    fileList.add(extraFileName)
                    i++
                    continue@indexLoop
                }
            }
            break
        }

        psiFiles = fixture.configureByFiles(*fileList.toTypedArray())
        files = fileList
    }

    /** Returns the target of the change signature handler at the caret. It runs in a read action. */
    fun findTargetElement(): PsiElement? = runReadAction {
        val provider = LanguageRefactoringSupport.getInstance().forContext(file)
        provider!!.changeSignatureHandler!!.findTargetMember(file, editor)
    }

    fun doTestTargetElement(code: String, expectedClass: KClass<*>) {
        fixture.configureByText("dummy.kt", code)
        val element = findTargetElement()!!
        assertEquals(expectedClass, element::class)
    }

    fun createExpressionWithImports(context: PsiElement, expression: String, imports: List<String>): KtExpression? {
        val fragment = KtPsiFactory(project).createExpressionCodeFragment(expression, context)
        project.executeWriteCommand("add imports and qualifiers") {
            fragment.addImportsFromString(imports.joinToString(separator = KtCodeFragment.IMPORT_SEPARATOR) { "import $it" })
            AddQualifiersUtil.addQualifiersRecursively(fragment)
        }

        return fragment.getContentElement()
    }

    fun doTest(configureFiles: Boolean = true, configure: KotlinChangeInfo.() -> Unit = {}) {
        doTestWithIgnoredDirective {
            if (configureFiles) {
                configureFiles()
            }
            withCustomCompilerOptions(fileText(), project, fixture.module) {
                doRefactoring(configure)
                compareEditorsWithExpectedData()
            }
        }
    }

    private fun createChangeInfo(): KotlinChangeInfo {
        val element = findTargetElement()?.unwrapped as KtElement
        val targetElement = KotlinChangeSignatureHandler.findDeclaration(element, element, project, editor) as KtNamedDeclaration
        val superMethod = (checkSuperMethods(
            targetElement,
            emptyList(),
            RefactoringBundle.message("to.refactor")
        ).last() as KtNamedDeclaration).takeIf { !file.name.contains("OverriderOnly") } ?: targetElement
        return KotlinChangeInfo(KotlinMethodDescriptor(superMethod))
    }

    private fun doRefactoring(configure: KotlinChangeInfo.() -> Unit) {
        runInEdtAndWait {
            KotlinChangeSignatureProcessor(project, createChangeInfo().apply { configure() }).run()
        }
    }

    /**
     * Off the EDT, [JavaCodeInsightTestFixture.checkResultByFile] wraps a [FileComparisonFailedError] in a [RuntimeException].
     * This function throws the [FileComparisonFailedError] itself.
     */
    private fun checkResultByFile(file: String, afterFilePath: String) {
        try {
            fixture.checkResultByFile(file, afterFilePath, true)
        } catch (e: RuntimeException) {
            throw e.cause as? FileComparisonFailedError ?: e
        }
    }

    private fun compareEditorsWithExpectedData() {
        val checkErrorsAfter = InTextDirectivesUtils.isDirectiveDefined(fileText(), "// CHECK_ERRORS_AFTER")
        for ((file, psiFile) in files zip psiFiles) {
            val afterFilePath: String = getAfterFilePath(file)
            try {
                checkResultByFile(file, afterFilePath)
            } catch (e: FileComparisonFailedError) {
                KotlinTestUtils.assertEqualsToFile(File(testDataDirectory, afterFilePath), runReadAction { psiFile.text })
            }

            if (checkErrorsAfter && psiFile is KtFile) {
                runReadAction {
                    DirectiveBasedActionUtils.checkForUnexpectedErrors(psiFile, diagnosticsProvider = ::diagnosticsOf)
                }
            }
        }
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun diagnosticsOf(ktFile: KtFile): List<Diagnostic> = allowAnalysisOnEdt {
        analyze(ktFile) {
            ktFile.diagnostics().map { diagnostic ->
                val severity = when (diagnostic.severity) {
                    KaSeverity.ERROR -> Severity.ERROR
                    KaSeverity.WARNING -> Severity.WARNING
                    KaSeverity.INFO -> Severity.INFO
                }
                Diagnostic(diagnostic.factoryName, severity)
            }.toList()
        }
    }

    private fun getAfterFilePath(file: String): String {
        val afterFilePath = file.replace("Before.", "After.$SUFFIX.")
        if (File(testDataDirectory, afterFilePath).exists()) {
            return afterFilePath
        }
        return file.replace("Before.", "After.")
    }

    private fun fileText(): String = runReadAction { file!!.text }

    private fun doTestWithIgnoredDirective(action: () -> Unit) {
        try {
            action()
        }
        catch (t: Throwable) {
            if (!InTextDirectivesUtils.isDirectiveDefined(fileText(), IGNORE_DIRECTIVE)) {
                throw t
            }
            return
        }
        if (InTextDirectivesUtils.isDirectiveDefined(fileText(), IGNORE_DIRECTIVE)) {
            throw AssertionError("Seems that test passes")
        }
    }

    fun doTestAndIgnoreConflicts(configure: KotlinChangeInfo.() -> Unit = {}) {
        withIgnoredConflicts<Throwable> {
            doTest(configure = configure)
        }
    }

    fun doTestConflict(configure: KotlinChangeInfo.() -> Unit = {}) = runAndCheckConflicts {
        configureFiles()

        withCustomCompilerOptions(fileText(), project, fixture.module) {
            doRefactoring(configure)
            compareEditorsWithExpectedData()
        }
    }

    fun doTestUnmodifiable(configure: KotlinChangeInfo.() -> Unit = {}) {
        doTestWithIgnoredDirective {
            try {
                configureFiles()
                doRefactoring(configure)
                compareEditorsWithExpectedData()

                fail<Unit>("No conflicts found")
            } catch (e: RuntimeException) {
                if ((e.message ?: "").contains("Cannot modify file")) return@doTestWithIgnoredDirective

                val message = when {
                    e is BaseRefactoringProcessor.ConflictsInTestsException -> StringUtil.join(e.messages.sorted(), "\n")
                    e is CommonRefactoringUtil.RefactoringErrorHintException -> e.message
                    e.message!!.startsWith("Refactoring cannot be performed") -> e.message
                    else -> throw e
                }

                val conflictsFile = getConflictsFile()
                PlatformTestUtil.assertSameLinesWithFile(conflictsFile.absolutePath, message!!)
            }

        }
    }

    private fun getConflictsFile(): File {
        val temp = File(testDataDirectory, testName + "Messages.$SUFFIX.txt")
        if (temp.exists()) {
            return temp
        }
        return File(testDataDirectory, testName + "Messages.txt")
    }

    fun doJavaTest(configure: JavaRefactoringConfiguration.() -> Unit) {
        doTestWithIgnoredDirective {
            configureFiles()

            val targetElement = runReadAction {
                TargetElementUtil.findTargetElement(editor, ELEMENT_NAME_ACCEPTED or REFERENCED_ELEMENT_ACCEPTED)
            }
            val targetMethod = targetElement as? PsiMethod ?: throw AssertionError("<caret> is not on method name")

            runInEdtAndWait {
                JavaRefactoringConfiguration(targetMethod).apply { configure() }.createProcessor().run()
            }

            compareEditorsWithExpectedData()
        }
    }

    fun doJavaTestConflict(configure: JavaRefactoringConfiguration.() -> Unit) = runAndCheckConflicts { doJavaTest(configure) }

    fun runAndCheckConflicts(testAction: () -> Unit) {
        doTestWithIgnoredDirective {
            try {
                testAction()
                fail<Unit>("No conflicts found")
            } catch (e: Throwable) {
                val message = when {
                    e is BaseRefactoringProcessor.ConflictsInTestsException -> StringUtil.join(e.messages.sorted(), "\n")
                    e is CommonRefactoringUtil.RefactoringErrorHintException -> e.message
                    e is RuntimeException && e.message!!.startsWith("Refactoring cannot be performed") -> e.message
                    else -> throw e
                }
                val conflictsFile = getConflictsFile()
                PlatformTestUtil.assertSameLinesWithFile(conflictsFile.absolutePath, message!!)
            }
        }
    }

    private companion object {
        val EXTENSIONS = arrayOf(".kt", ".java")
        const val SUFFIX = "k2"
        const val IGNORE_DIRECTIVE = "// IGNORE_K2"
    }
}

/** The change of a Java method in a test. [createProcessor] gives the processor of the change. */
class JavaRefactoringConfiguration(val method: PsiMethod) {
    val project = method.project

    var newName = method.name
    var newReturnType: PsiType = method.returnType ?: PsiTypes.voidType()
    val newParameters = ArrayList<ParameterInfoImpl>()
    val parameterPropagationTargets = LinkedHashSet<PsiMethod>()

    val psiFactory: PsiElementFactory
        get() = JavaPsiFacade.getInstance(project).elementFactory

    val objectPsiType: PsiType
        get() = PsiType.getJavaLangObject(method.manager, project.allScope())

    val stringPsiType: PsiType
        get() = PsiType.getJavaLangString(method.manager, project.allScope())

    var newVisibility = VisibilityUtil.getVisibilityModifier(method.modifierList)

    init {
        method.parameterList.parameters
                .withIndex()
                .mapTo(newParameters) {
                    val (i, param) = it
                    ParameterInfoImpl(i, param.name, param.type)
                }
    }

    fun createProcessor(): ChangeSignatureProcessor = ChangeSignatureProcessor(
        project,
        method,
        false,
        newVisibility,
        newName,
        CanonicalTypes.createTypeWrapper(newReturnType),
        newParameters.toTypedArray(),
        arrayOf(),
        parameterPropagationTargets,
        emptySet<PsiMethod>()
    )
}

/** The default value `42` for a new parameter. */
val KotlinChangeInfo.kotlinDefaultIntValue: KtExpression get() = KtPsiFactory(method.project).createExpression("42")

fun KotlinChangeInfo.createKotlinStringParameter(name: String = "s", defaultValueForCall: KtExpression? = null) =
    createKotlinParameter(name, "String", defaultValueForCall)

fun KotlinChangeInfo.createKotlinIntParameter(
    name: String = "i",
    defaultValueForCall: KtExpression? = null,
    defaultValueAsDefaultParameter: Boolean = false,
) = createKotlinParameter(name, "Int", defaultValueForCall, defaultValueAsDefaultParameter)

fun KotlinChangeInfo.createKotlinParameter(
    name: String,
    originalType: String?,
    defaultValueForCall: KtExpression? = null,
    defaultValueAsDefaultParameter: Boolean = false,
    currentType: String? = null
): KotlinParameterInfo = KotlinParameterInfo(
    name = name,
    originalType = KotlinTypeInfo(originalType, method),
    defaultValueForCall = defaultValueForCall,
    defaultValueAsDefaultParameter = defaultValueAsDefaultParameter,
    valOrVar = defaultValOrVar(method),
    defaultValue = defaultValueForCall?.takeIf { defaultValueAsDefaultParameter },
    context = method
).apply {
    if (currentType != null) {
        setType(currentType)
    }
}

fun KotlinChangeInfo.addNewIntParameterWithValue(asParameter: Boolean, index: Int? = null) {
    val newIntParameter = createKotlinIntParameter(defaultValueForCall = kotlinDefaultIntValue,
                                                   defaultValueAsDefaultParameter = asParameter)
    if (index != null) {
        addParameter(newIntParameter, index)
    } else {
        addParameter(newIntParameter)
    }
}

fun KotlinChangeInfo.swapParameters(i: Int, j: Int) {
    val newParameters = newParameters
    val temp = newParameters[i]
    setNewParameter(i, newParameters[j])
    setNewParameter(j, temp)
}
