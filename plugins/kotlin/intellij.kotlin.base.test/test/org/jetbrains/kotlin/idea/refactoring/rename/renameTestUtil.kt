// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.rename

import com.google.gson.JsonObject
import com.intellij.codeInsight.TargetElementUtil
import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.lang.properties.psi.Property
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.extensions.Extensions
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPackage
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.impl.ModPlanFlowUi
import com.intellij.refactoring.modplan.impl.ModPlanTestFlowUi
import com.intellij.refactoring.rename.PsiElementRenameHandler
import com.intellij.refactoring.rename.RenameHandlerRegistry
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.refactoring.rename.RenamePsiPackageProcessor
import com.intellij.refactoring.rename.inplace.VariableInplaceRenameHandler
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.asJava.finder.KtLightPackage
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.base.util.getNullableString
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.refactoring.refreshRecursively
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.TestFixtureExtension
import org.jetbrains.kotlin.idea.test.createTextEditorBasedDataContext
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.FqNameUnsafe
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.isSubpackageOf
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.nio.file.Path

enum class RenameType {
    JAVA_CLASS,
    JAVA_METHOD,
    KOTLIN_CLASS,
    KOTLIN_FUNCTION,
    KOTLIN_PROPERTY,

    /**
     * Kotlin enum entries are classes in FE10 (represented as `LazyClassDescriptor`s), but variables/callables in FIR (represented as
     * `FirEnumEntry`, which is a `FirVariable`). Hence, they have to be treated separately from classes and callables in test data.
     */
    KOTLIN_ENUM_ENTRY,

    KOTLIN_PACKAGE,
    MARKED_ELEMENT,
    FILE,
    BUNDLE_PROPERTY,
    AUTO_DETECT
}

/** The rename of [doRenameTest]: the project, the new name, the substituted element, the configuration and the search options. */
typealias RenameRunner = (Project, String, PsiElement?, JsonObject, Boolean, Boolean) -> Unit

/**
 * Returns the descriptor of the rename test of the JSON configuration file [mainFile].
 * A `libraries` value gives a descriptor with the Kotlin runtime and the libraries.
 * A `withRuntime` value gives the descriptor with the Kotlin runtime.
 * Each other test gets [defaultDescriptor].
 */
fun renameProjectDescriptor(mainFile: File, defaultDescriptor: LightProjectDescriptor): LightProjectDescriptor {
    val renameObject = loadTestConfiguration(mainFile)
    val withRuntime = renameObject.getNullableString("withRuntime")
    val libraryInfos = renameObject.getAsJsonArray("libraries")?.map { it.asString!! }
    if (libraryInfos != null) {
        val jarPaths = listOf(TestKotlinArtifacts.kotlinStdlib) + libraryInfos.map { libraryInfo ->
            if ("@" in libraryInfo) {
                Path.of(PlatformTestUtil.getCommunityPath(), libraryInfo.substringAfter("@"))
            } else {
                ConfigLibraryUtil.ATTACHABLE_LIBRARIES[libraryInfo]?.toPath()
            }
        }
        return KotlinWithJdkAndRuntimeLightProjectDescriptor(jarPaths, listOf(TestKotlinArtifacts.kotlinStdlibSources))
    }

    if (withRuntime != null) {
        return KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
    }
    return defaultDescriptor
}

/**
 * Runs the rename test of the JSON configuration file [path], and compares the project with the expected directory.
 *
 * The directory of [path] holds the `before` directory, the `after` directory and the configuration.
 * The test copies the `before` directory to the source root, renames the element that the `type` value selects, and compares the
 * source root with the `after` directory.
 * [findPsiDeclarationToRename] finds the Kotlin declaration of a Kotlin target. [runRename] renames the substituted element.
 * [configExtra] gets the source root and the configuration before the rename of a marked element or an automatic detection.
 * The `options` value sets the compiler options, and the `fixtureClasses` value loads the [TestFixtureExtension] classes for the test.
 * The `hint` value gives the expected error hint. When `enabledInK2` is `false`, the test must fail.
 *
 * The rename runs on the EDT with the analysis allowed there, as in the JUnit 3 test. A rename that starts at the caret also moves the
 * caret and calls the handler in that EDT block. The element search runs in a read action.
 * The fixture classes change the module in a write action, so they load and unload on the EDT.
 */
fun doRenameTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    findPsiDeclarationToRename: (contextFile: KtFile, target: KotlinTarget) -> PsiElement,
    runRename: RenameRunner = ::runRenameProcessor,
    configExtra: (rootDir: VirtualFile, renameParamsObject: JsonObject) -> Unit = { _, _ -> },
) {
    val testFile = File(path)
    val renameObject = loadTestConfiguration(testFile)
    val test = RenameTest(fixture, testFile, findPsiDeclarationToRename, runRename, configExtra)
    val options = renameObject.getNullableString("options")
    if (options != null) {
        withCustomCompilerOptions("// COMPILER_ARGUMENTS: $options", fixture.project, fixture.module) {
            test.doTest(renameObject)
        }
    }
    else {
        test.doTest(renameObject)
    }
}

private class RenameTest(
    private val myFixture: JavaCodeInsightTestFixture,
    private val testFile: File,
    private val findPsiDeclarationToRename: (contextFile: KtFile, target: KotlinTarget) -> PsiElement,
    private val runRename: RenameRunner,
    private val configExtra: (rootDir: VirtualFile, renameParamsObject: JsonObject) -> Unit,
) {
    private val project: Project get() = myFixture.project

    fun doTest(renameObject: JsonObject) {
        val testIsEnabledInK2 = renameObject.get("enabledInK2")?.asBoolean ?: true

        val result = runCatching {
            val renameTypeStr = renameObject.getString("type")

            val hintsDirective = setOfNotNull(renameObject.getNullableString("hint"), renameObject.getNullableString("k1Hint"))

            val fixtureClasses = renameObject.getAsJsonArray("fixtureClasses")?.map { it.asString } ?: emptyList()

            try {
                runInEdtAndWait { fixtureClasses.forEach { TestFixtureExtension.Companion.loadFixture(it, myFixture.module) } }

                when (RenameType.valueOf(renameTypeStr)) {
                    RenameType.JAVA_CLASS -> renameJavaClassTest(renameObject)
                    RenameType.JAVA_METHOD -> renameJavaMethodTest(renameObject)
                    RenameType.KOTLIN_CLASS -> renameKotlinClassTest(renameObject)
                    RenameType.KOTLIN_FUNCTION -> renameKotlinFunctionTest(renameObject)
                    RenameType.KOTLIN_PROPERTY -> renameKotlinPropertyTest(renameObject)
                    RenameType.KOTLIN_ENUM_ENTRY -> renameKotlinEnumEntryTest(renameObject)
                    RenameType.KOTLIN_PACKAGE -> renameKotlinPackageTest(renameObject)
                    RenameType.MARKED_ELEMENT -> renameMarkedElement(renameObject)
                    RenameType.FILE -> renameFile(renameObject)
                    RenameType.BUNDLE_PROPERTY -> renameBundleProperty(renameObject)
                    RenameType.AUTO_DETECT -> renameWithAutoDetection(renameObject)
                }

                if (hintsDirective.isNotEmpty()) {
                    fail<Unit>("""Hint "${hintsDirective.first()}" was expected""")
                }
            } catch (e: Exception) {
                if (e !is CommonRefactoringUtil.RefactoringErrorHintException && e !is BaseRefactoringProcessor.ConflictsInTestsException) throw e

                val hintExceptionUnquoted = StringUtil.unquoteString(e.message!!)
                if (hintsDirective.isNotEmpty()) {
                    assertTrue(
                        hintsDirective.contains(hintExceptionUnquoted),
                        "Expected one of $hintsDirective but was $hintExceptionUnquoted",
                    )
                } else {
                    fail<Unit>("""Unexpected "hint: $hintExceptionUnquoted" """)
                }
            } finally {
                runInEdtAndWait { fixtureClasses.forEach { TestFixtureExtension.Companion.unloadFixture(it) } }
            }
        }
        result.fold(
            onSuccess = { require(testIsEnabledInK2) { "This test passes and should be enabled!" } },
            onFailure = { exception -> if (testIsEnabledInK2) throw exception }
        )
    }

    private fun renameMarkedElement(renameParamsObject: JsonObject) {
        val mainFilePath = renameParamsObject.getString("mainFile")

        doTestCommittingDocuments { rootDir ->
            configExtra(rootDir, renameParamsObject)
            val psiFile = myFixture.configureFromTempProjectFile(mainFilePath)

            // The editor of the marker lives until the rename ends, so the whole rename runs in one EDT block.
            runRenameOnEdt { doRenameMarkedElement(renameParamsObject, psiFile, runRename) }
        }
    }

    private fun renameJavaClassTest(renameParamsObject: JsonObject) {
        val classFQN = renameParamsObject.getString("classId").toClassId().asSingleFqName().asString()
        val newName = renameParamsObject.getString("newName")

        doTestCommittingDocuments {
            val aClass = runReadAction { myFixture.javaFacade.findClass(classFQN, project.allScope())!! }

            runRenameOnEdt {
                val substitution = RenamePsiElementProcessor.forElement(aClass).substituteElementToRename(aClass, null)
                runRename(project, newName, substitution, renameParamsObject, true, true)
            }
        }
    }

    private fun renameJavaMethodTest(renameParamsObject: JsonObject) {
        val classFQN = renameParamsObject.getString("classId").toClassId().asSingleFqName().asString()
        val methodSignature = renameParamsObject.getString("methodSignature")
        val newName = renameParamsObject.getString("newName")

        doTestCommittingDocuments {
            val method = runReadAction {
                val javaFacade = myFixture.javaFacade
                val aClass = javaFacade.findClass(classFQN, GlobalSearchScope.moduleScope(myFixture.module))!!

                val methodText = javaFacade.elementFactory.createMethodFromText("$methodSignature{}", null)
                aClass.findMethodBySignature(methodText, false)
            }

            if (method == null) throw IllegalStateException("Method with signature '$methodSignature' wasn't found in class $classFQN")

            runRenameOnEdt {
                val substitution = RenamePsiElementProcessor.forElement(method).substituteElementToRename(method, null)
                runRename(project, newName, substitution, renameParamsObject, false, false)
            }
        }
    }

    private fun renameKotlinFunctionTest(renameParamsObject: JsonObject) {
        val target = KotlinTarget.fromJson(renameParamsObject)
        require(target is KotlinTarget.Callable && target.type == KotlinTarget.CallableType.FUNCTION)

        renameKotlinTarget(target, renameParamsObject)
    }

    private fun renameKotlinPropertyTest(renameParamsObject: JsonObject) {
        val target = KotlinTarget.fromJson(renameParamsObject)
        require(target is KotlinTarget.Callable && target.type == KotlinTarget.CallableType.PROPERTY)

        renameKotlinTarget(target, renameParamsObject)
    }

    private fun renameKotlinClassTest(renameParamsObject: JsonObject) {
        val target = KotlinTarget.fromJson(renameParamsObject)
        require(target is KotlinTarget.Classifier)

        renameKotlinTarget(target, renameParamsObject)
    }

    private fun renameKotlinEnumEntryTest(renameParamsObject: JsonObject) {
        val target = KotlinTarget.fromJson(renameParamsObject)
        require(target is KotlinTarget.EnumEntry)

        renameKotlinTarget(target, renameParamsObject)
    }

    private fun renameKotlinPackageTest(renameParamsObject: JsonObject) {
        val fqn = FqNameUnsafe(renameParamsObject.getString("fqn")).toSafe()
        val newName = renameParamsObject.getString("newName")
        val mainFilePath = renameParamsObject.getNullableString("mainFile") ?: "${getTestDirName()}.kt"

        doTestCommittingDocuments {
            val mainFile = myFixture.configureFromTempProjectFile(mainFilePath) as KtFile

            val psiElement = runReadAction {
                val fileFqn = mainFile.packageFqName
                assertTrue(fileFqn.isSubpackageOf(fqn), "File '${mainFilePath}' should have package containing ${fqn}")

                val packageDirective = mainFile.packageDirective!!
                val packageSegment = packageDirective.packageNames[fqn.pathSegments().size - 1]
                val segmentReference = packageSegment.mainReference

                segmentReference.resolve()
                    ?: error("unable to resolve '${segmentReference.element.text}' from $packageDirective '${packageDirective.text}'")
            }

            runRenameOnEdt {
                val substitution = RenamePsiElementProcessor.forElement(psiElement).substituteElementToRename(psiElement, null)
                runRename(project, newName, substitution, renameParamsObject, true, true)
            }
        }
    }

    private fun renameFile(renameParamsObject: JsonObject) {
        val file = renameParamsObject.getString("file")
        val newName = renameParamsObject.getString("newName")

        doTestCommittingDocuments {
            val psiFile = myFixture.configureFromTempProjectFile(file)

            runRenameOnEdt { runRename(project, newName, psiFile, renameParamsObject, true, true) }
        }
    }

    private fun renameBundleProperty(renameParamsObject: JsonObject) {
        val file = renameParamsObject.getString("file")
        val oldName = renameParamsObject.getString("oldName")
        val newName = renameParamsObject.getString("newName")

        doTestCommittingDocuments {
            val mainFile = myFixture.configureFromTempProjectFile(file) as PropertiesFile
            val property = runReadAction { mainFile.findPropertyByKey(oldName) as Property }

            runRenameOnEdt { runRename(project, newName, property, renameParamsObject, true, true) }
        }
    }

    private fun renameKotlinTarget(
        target: KotlinTarget,
        renameParamsObject: JsonObject,
    ) {
        val newName = renameParamsObject.getString("newName")
        val mainFilePath = renameParamsObject.getNullableString("mainFile") ?: "${getTestDirName()}.kt"

        doTestCommittingDocuments {
            val ktFile = myFixture.configureFromTempProjectFile(mainFilePath) as KtFile

            val psiElement = runReadAction { findPsiDeclarationToRename(ktFile, target) }

            // The Java processor always chooses renaming the base element when running in unit test mode,
            // so if we want to rename only the inherited element, we need to skip the substitutor.
            val skipSubstitute = renameParamsObject["skipSubstitute"]?.asBoolean ?: false
            runRenameOnEdt {
                val substitution = if (skipSubstitute)
                    psiElement
                else
                    RenamePsiElementProcessor.forElement(psiElement).substituteElementToRename(psiElement, null)

                runRename(project, newName, substitution, renameParamsObject, true, true)
            }
            runReadAction { PsiTestUtil.checkFileStructure(ktFile) }
        }
    }

    private fun renameWithAutoDetection(renameParamsObject: JsonObject) {
        val mainFilePath = renameParamsObject.getString("mainFile")
        val newName = renameParamsObject.getString("newName")

        doTestCommittingDocuments { rootDir ->
            configExtra(rootDir, renameParamsObject)

            val psiFile = myFixture.configureFromTempProjectFile(mainFilePath)

            // The caret, the data context and the handler belong to one rename, which can be an in-place rename on the editor.
            runRenameOnEdt {
                val editor = myFixture.editor
                val doc = PsiDocumentManager.getInstance(project).getDocument(psiFile)!!
                val marker = doc.extractMarkerOffset(project, "/*rename*/")
                assert(marker != -1)

                editor.caretModel.moveToOffset(marker)
                val currentCaret = editor.caretModel.currentCaret
                val dataContext = createTextEditorBasedDataContext(project, editor, currentCaret) {
                    add(PsiElementRenameHandler.DEFAULT_NAME, newName)
                }

                var handler = RenameHandlerRegistry.getInstance().getRenameHandler(dataContext) ?: return@runRenameOnEdt
                assertTrue(handler.isAvailableOnDataContext(dataContext))
                if (handler is KotlinRenameDispatcherHandler) {
                    handler = handler.getRenameHandler(dataContext)!!
                }

                if (handler is VariableInplaceRenameHandler && renameParamsObject.get("forceInlineRename")?.asBoolean != false) {
                    val elementToRename = psiFile.findElementAt(currentCaret.offset)!!.getNonStrictParentOfType<PsiNamedElement>()!!
                    CodeInsightTestUtil.doInlineRename(handler, newName, editor, elementToRename)
                } else {
                    handler.invoke(project, editor, psiFile, dataContext)
                }
            }
        }
    }

    /** The name of the directory of the test with an uppercase first letter, as the JUnit 3 test took it from the test name. */
    private fun getTestDirName(): String = testFile.parentFile.name.replaceFirstChar { it.uppercaseChar() }

    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun runRenameOnEdt(action: () -> Unit) {
        runInEdtAndWait { allowAnalysisOnEdt(action) }
    }

    /**
     * The `before` and `after` directories are next to the configuration file.
     * The document commits, the saves and the directory comparison run on the EDT.
     */
    private fun doTestCommittingDocuments(action: (VirtualFile) -> Unit) {
        myFixture.testDataPath = testFile.parent
        val beforeVFile = myFixture.copyDirectoryToProject("before", "")
        runInEdtAndWait { PsiDocumentManager.getInstance(project).commitAllDocuments() }

        val afterDir = File(testFile.parentFile, "after")
        action(beforeVFile)

        runInEdtAndWait {
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            FileDocumentManager.getInstance().saveAllDocuments()

            val afterVFile = StandardFileSystems.local().findFileByPath(afterDir.absolutePath)?.apply {
                refreshRecursively(this)
            } ?: error("`after` directory not found")

            PlatformTestUtil.assertDirectoriesEqual(afterVFile, beforeVFile)
        }
    }
}

/** The Kotlin declaration that a rename test renames, as the configuration of the test gives it. */
sealed interface KotlinTarget {
    enum class CallableType {
        FUNCTION, PROPERTY
    }

    class Callable(val callableId: CallableId, val type: CallableType) : KotlinTarget

    class Classifier(val classId: ClassId) : KotlinTarget

    class EnumEntry(val enumClassId: ClassId, val enumEntryName: Name) : KotlinTarget {
        val classId: ClassId get() = enumClassId.createNestedClassId(enumEntryName)
        val callableId: CallableId get() = CallableId(enumClassId, enumEntryName)
    }

    companion object {
        fun fromJson(renameParamsObject: JsonObject): KotlinTarget {
            val packageFqn = renameParamsObject.getNullableString("packageFqn")?.let(::FqName)
            val classId = renameParamsObject.getNullableString("classId")?.toClassId()

            if (classId != null && packageFqn != null) {
                throw AssertionError("Both classId and packageFqn are defined. Where should I search: in class or in package?")
            } else if (classId == null && packageFqn == null) {
                throw AssertionError("Define classId or packageFqn")
            }

            val enumEntryName = renameParamsObject.getNullableString("enumEntryName")?.let(Name::identifier)
            if (enumEntryName != null) {
                return EnumEntry(classId!!, enumEntryName)
            }

            val oldName = renameParamsObject.getNullableString("oldName")?.let(Name::identifier)

            if (oldName == null) return Classifier(classId!!)

            val callableId = if (packageFqn != null) {
                CallableId(packageFqn, oldName)
            } else {
                CallableId(classId!!, oldName)
            }

            val callableType = when (val renameType = RenameType.valueOf(renameParamsObject.getString("type"))) {
                RenameType.KOTLIN_FUNCTION -> CallableType.FUNCTION
                RenameType.KOTLIN_PROPERTY -> CallableType.PROPERTY
                else -> error("Unexpected rename type ${renameType}")
            }

            return Callable(callableId, callableType)
        }
    }
}

private fun String.toClassId(): ClassId = ClassId.Companion.fromString(this)

fun runRenameProcessor(
    project: Project,
    newName: String,
    substitution: PsiElement?,
    renameParamsObject: JsonObject,
    isSearchInComments: Boolean,
    isSearchTextOccurrences: Boolean
) {
    if (substitution == null) return

    fun createProcessor(): BaseRefactoringProcessor {
        if (substitution is PsiPackage && substitution !is KtLightPackage) {
            val oldName = substitution.qualifiedName
            if (StringUtil.getPackageName(oldName) != StringUtil.getPackageName(newName)) {
                return RenamePsiPackageProcessor.createRenameMoveProcessor(
                    newName,
                    substitution,
                    isSearchInComments,
                    isSearchTextOccurrences
                )
            }
        }

        return RenameProcessor(project, substitution, newName, isSearchInComments, isSearchTextOccurrences)
    }

    val processor = createProcessor()

    if (renameParamsObject["overloadRenamer.onlyPrimaryElement"]?.asBoolean == true) {
        with(AutomaticOverloadsRenamer) { substitution.elementFilter = { false } }
    }
    if (processor is RenameProcessor) {
        @Suppress("DEPRECATION")
        Extensions.getExtensions(AutomaticRenamerFactory.EP_NAME).forEach { processor.addRenamerFactory(it) }
    }
    val answers = Disposer.newDisposable()
    try {
        // The rename of a Java accessor asks whether the other accessor of the property is renamed too, see KotlinAwareJavaGetterRenameProcessor.
        renameParamsObject["renameOtherAccessor"]?.asBoolean?.let { renamesOtherAccessor ->
            ApplicationManager.getApplication().replaceService(ModPlanFlowUi::class.java, object : ModPlanTestFlowUi() {
                override fun ask(project: Project, title: String, question: ModPlanQuestion, initialValues: ModPlanOptionValues) =
                    initialValues.with(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR, renamesOtherAccessor)
            }, answers)
        }
        processor.run()
    }
    finally {
        Disposer.dispose(answers)
    }
}

fun doRenameMarkedElement(
    renameParamsObject: JsonObject,
    psiFile: PsiFile,
    rename: (Project, String, PsiElement?, JsonObject, Boolean, Boolean) -> Unit = ::runRenameProcessor,
) {
    val project = psiFile.project
    val newName = renameParamsObject.getString("newName")

    val doc = PsiDocumentManager.getInstance(project).getDocument(psiFile)!!
    val marker = doc.extractMarkerOffset(project, "/*rename*/")
    assert(marker != -1)

    val editorFactory = EditorFactory.getInstance()
    var editor = editorFactory.getEditors(doc).firstOrNull()
    var shouldReleaseEditor = false
    if (editor == null) {
        editor = editorFactory.createEditor(doc)
        shouldReleaseEditor = true
    }

    try {
        val isByRef = renameParamsObject["byRef"]?.asBoolean ?: false
        val isInjected = renameParamsObject["injected"]?.asBoolean ?: false
        var currentEditor = editor!!
        var currentFile: PsiFile = psiFile
        if (isByRef || isInjected) {
            currentEditor.caretModel.moveToOffset(marker)
            if (isInjected) {
                currentFile = InjectedLanguageUtil.findInjectedPsiNoCommit(psiFile, marker)!!
                currentEditor = InjectedLanguageUtil.getInjectedEditorForInjectedFile(editor, currentFile)
            }
        }
        val toRename = if (isByRef) {
            TargetElementUtil.findTargetElement(currentEditor, TargetElementUtil.getInstance().allAccepted)!!
        } else {
            currentFile.findElementAt(marker)!!.getNonStrictParentOfType<PsiNamedElement>()!!
        }

        val substitution = RenamePsiElementProcessor.forElement(toRename).substituteElementToRename(toRename, null)

        val searchInComments = renameParamsObject["searchInComments"]?.asBoolean ?: true
        val searchInTextOccurrences = renameParamsObject["searchInTextOccurrences"]?.asBoolean ?: true
        rename(project, newName, substitution, renameParamsObject, searchInComments, searchInTextOccurrences)
    } finally {
        if (shouldReleaseEditor) {
            editorFactory.releaseEditor(editor!!)
        }
    }
}
