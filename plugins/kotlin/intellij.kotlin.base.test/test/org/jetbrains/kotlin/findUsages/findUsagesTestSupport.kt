// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("FindUsagesTestSupport")

package org.jetbrains.kotlin.findUsages

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.diagnostic.ThreadDumper
import com.intellij.find.FindManager
import com.intellij.find.findUsages.FindUsagesHandler
import com.intellij.find.findUsages.FindUsagesOptions
import com.intellij.find.findUsages.JavaFindUsagesHandler
import com.intellij.find.findUsages.JavaFindUsagesHandlerFactory
import com.intellij.find.impl.FindManagerImpl
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.lang.jvm.JvmModifier
import com.intellij.lang.properties.psi.PropertiesFile
import com.intellij.lang.properties.psi.Property
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.usageView.UsageInfo
import com.intellij.usages.TextChunk
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.impl.FileStructureGroupRuleProvider
import com.intellij.usages.impl.rules.UsageType
import com.intellij.usages.impl.rules.UsageTypeProvider
import com.intellij.usages.rules.ImportFilteringRule
import com.intellij.usages.rules.UsageFilteringRule
import com.intellij.usages.rules.UsageGroupingRule
import com.intellij.util.CommonProcessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.projectStructure.RootKindFilter
import org.jetbrains.kotlin.idea.base.projectStructure.matches
import org.jetbrains.kotlin.idea.base.searching.usages.KotlinFunctionFindUsagesOptions
import org.jetbrains.kotlin.idea.base.searching.usages.KotlinPropertyFindUsagesOptions
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.util.CHECK_SUPER_METHODS_YES_NO_DIALOG
import org.jetbrains.kotlin.idea.base.util.clearDialogsResults
import org.jetbrains.kotlin.idea.base.util.projectScope
import org.jetbrains.kotlin.idea.base.util.runReadActionInSmartMode
import org.jetbrains.kotlin.idea.base.util.setDialogsResult
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.findUsages.KotlinFindUsagesSupport
import org.jetbrains.kotlin.idea.search.usagesSearch.ExpressionsOfTypeProcessor
import org.jetbrains.kotlin.idea.test.Diagnostic
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestFixtureExtension
import org.jetbrains.kotlin.idea.test.kmp.KMPProjectDescriptorTestUtilities
import org.jetbrains.kotlin.idea.test.kmp.KMPTest
import org.jetbrains.kotlin.idea.test.kmp.KMPTestPlatform
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.io.StringWriter

/**
 * The frontend and the compiler reference index mode of a find usages test.
 * [isFir] selects the `fir.results.txt` file when it exists, and [isCri] reads the `CRI_IGNORE` directive.
 */
enum class FindUsageTestType(val isFir: Boolean, val isCri: Boolean) {
    DEFAULT(isFir = false, isCri = false),
    FIR(isFir = true, isCri = false),

    CRI(isFir = false, isCri = true),
    FIR_CRI(isFir = true, isCri = true),
}

/**
 * Runs the find usages test of the main file [path] on [configurator], and compares the usages with the `results.txt` file.
 *
 * The test configures the main file and each file of its directory with the same name prefix.
 * The `PSI_ELEMENT`, `OPTIONS`, `FIND_BY_REF`, `FIXTURE_CLASS`, filtering and grouping directives of the main file control the search.
 * The `IGNORE`, `FIR_IGNORE` and `CRI_IGNORE` directives pass the test without a check.
 * [extraConfig] runs after the fixture classes load and before the configuration of the files.
 * [executionWrapper] must call its argument once or more, with the test type of each search.
 *
 * The function runs on the thread of the caller. It runs the PSI reads in a read action, and the fixture classes load on the EDT.
 */
@TestOnly
suspend fun <T : PsiElement> doFindUsageTest(
    path: String,
    extraConfig: suspend (path: String) -> Unit = { },
    configurator: KotlinFindUsageConfigurator,
    testType: FindUsageTestType = FindUsageTestType.DEFAULT,
    prefixForResults: String = "",
    ignoreLog: Boolean,
    testPlatform: KMPTestPlatform,
    executionWrapper: suspend (findUsageTest: suspend (FindUsageTestType) -> Unit) -> Unit = { it(testType) },
    diagnosticProvider: (KtFile) -> List<Diagnostic>,
) {
    val mainFile = File(path)

    val mainFileName = mainFile.name
    val mainFileText = FileUtil.loadFile(mainFile, true)
    val prefix = mainFileName.substringBefore(".") + "."

    val isPropertiesFile = FileUtilRt.getExtension(path) == "properties"

    InTextDirectivesUtils.findStringWithPrefixes(mainFileText, "// IGNORE: ")?.let {
        println("test $mainFileName is ignored")
        return
    }

    if (testType.isCri) {
        if (InTextDirectivesUtils.isDirectiveDefined(mainFileText, "// CRI_IGNORE")) {
            println("test $mainFileName is ignored (${testType.name})")
            return
        } else if (InTextDirectivesUtils.isDirectiveDefined(mainFileText, DirectiveBasedActionUtils.DISABLE_ERRORS_DIRECTIVE)) {
            return
        }
    }

    if (testType.isFir) {
        if (InTextDirectivesUtils.isDirectiveDefined(mainFileText, "// FIR_IGNORE")) {
            println("test $mainFileName is ignored (${testType.name})")
            return
        }
    }

    val isFindFileUsages = InTextDirectivesUtils.isDirectiveDefined(mainFileText, "## FIND_FILE_USAGES")

    @Suppress("UNCHECKED_CAST")
    val caretElementClass = (if (!isPropertiesFile) {
        val caretElementClassNames = InTextDirectivesUtils.findLinesWithPrefixesRemoved(mainFileText, "// PSI_ELEMENT: ")
        Class.forName(caretElementClassNames.single())
    } else if (isFindFileUsages) {
        PropertiesFile::class.java
    } else {
        Property::class.java
    }) as Class<T>

    val fixtureClasses = InTextDirectivesUtils.findListWithPrefixes(mainFileText, "// FIXTURE_CLASS: ")
    withContext(Dispatchers.EDT) {
        for (fixtureClass in fixtureClasses) {
            TestFixtureExtension.loadFixture(fixtureClass, configurator.module)
        }
    }

    try {
        extraConfig(path)

        val parser = OptionsParser.getParserByPsiElementClass(caretElementClass)

        val rootPath = path.substringBeforeLast(File.separator) + File.separator

        val rootDir = File(rootPath)
        val extraFiles = rootDir.listFiles { _, name ->
            if (!name.startsWith(prefix) || name == mainFileName) return@listFiles false

            val ext = FileUtilRt.getExtension(name)
            ext in SUPPORTED_EXTENSIONS && !name.endsWith(".results.txt")
        }.orEmpty()

        configurator.configureByFiles(listOf(mainFileName) + extraFiles.map(File::getName))

        readAction { KMPProjectDescriptorTestUtilities.validateTest(configurator.allFiles, testPlatform) }

        val project = configurator.project
        val javaFiles = readAction {
            FileTypeIndex.getFiles(JavaFileType.INSTANCE, project.projectScope()).mapNotNull { vFile ->
                val psiFile = vFile.toPsiFile(project) as PsiJavaFile
                val className = psiFile.classes.firstOrNull { it.hasModifier(JvmModifier.PUBLIC) }?.name ?: return@mapNotNull null
                Triple(psiFile, "$className.java", vFile.name)
            }
        }
        val javaNamesMap: Map<String, String> = withContext(Dispatchers.EDT) {
            javaFiles.associate { (psiFile, newFileName, oldFileName) ->
                configurator.renameElement(psiFile, newFileName)
                newFileName to oldFileName
            }
        }

        if (testType == FindUsageTestType.DEFAULT) {
            readAction { configurator.file as? KtFile }?.let { ktFile ->
                readAction {
                    DirectiveBasedActionUtils.checkForUnexpectedWarnings(ktFile, diagnosticsProvider = diagnosticProvider)
                    DirectiveBasedActionUtils.checkForUnexpectedErrors(ktFile, diagnosticsProvider = diagnosticProvider)
                }
            }
        }

        val caretElement = when {
            InTextDirectivesUtils.isDirectiveDefined(mainFileText, "// FIND_BY_REF") -> readAction {
                TargetElementUtil.findTargetElement(
                    configurator.editor,
                    TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED or TargetElementUtil.getInstance().referenceSearchFlags,
                )
            }

            isFindFileUsages -> configurator.file
            else -> readAction { configurator.elementAtCaret }
        }

        val psiElementAsTitle = readAction {
            when (caretElement) {
                is KtClass, is KtProperty, is KtParameter, is KtFunction ->
                    KotlinFindUsagesSupport.tryRenderDeclarationCompactStyle(caretElement as KtDeclaration)

                is PsiMethod -> {
                    val unwrapped = caretElement.unwrapped
                    if (unwrapped is KtDeclaration) {
                        KotlinFindUsagesSupport.renderDeclaration(unwrapped)
                    } else {
                        null
                    }
                }

                else -> null
            }
        }

        val expectedPsiElementAsTitle = InTextDirectivesUtils.findStringWithPrefixes(mainFileText, "// PSI_ELEMENT_AS_TITLE:")
        KotlinTestUtils.assertEqualsToFile(
            mainFile,
            mainFileText.replace(
                "// PSI_ELEMENT_AS_TITLE: \"$expectedPsiElementAsTitle\"\n",
                if (psiElementAsTitle != null) "// PSI_ELEMENT_AS_TITLE: \"$psiElementAsTitle\"\n" else ""
            )
        )

        assertInstanceOf(caretElementClass, caretElement!!)

        val isLibraryElement = readAction {
            val containingFile = caretElement.containingFile
            containingFile != null && RootKindFilter.libraryFiles.matches(containingFile)
        }

        val options = readAction { parser?.parse(mainFileText, project) }

        // Ensure that search by sources (if present) and decompiled declarations gives the same results
        val prefixForCheck = prefix + prefixForResults
        var wasExecuted = false
        executionWrapper { executionTestType ->
            wasExecuted = true
            if (isLibraryElement) {
                val originalElement = readAction { caretElement.originalElement }
                findUsagesAndCheckResults(
                    mainFileText,
                    prefixForCheck,
                    rootPath,
                    originalElement,
                    options,
                    project,
                    alwaysAppendFileName = false,
                    testType = executionTestType,
                    javaNamesMap = javaNamesMap,
                    ignoreLog = ignoreLog,
                    additionalErrorMessage = "on call from the caret element"
                )

                val navigationElement = readAction { caretElement.navigationElement }
                if (navigationElement !== originalElement) {
                    readAction {
                        if (navigationElement.originalElement != originalElement) {
                            println(originalElement.text)
                            println(navigationElement.text)
                        }
                    }
                    findUsagesAndCheckResults(
                        mainFileText,
                        prefixForCheck,
                        rootPath,
                        navigationElement,
                        options,
                        project,
                        alwaysAppendFileName = false,
                        testType = executionTestType,
                        javaNamesMap = javaNamesMap,
                        ignoreLog = ignoreLog,
                        additionalErrorMessage = "on call from the declaration in library"
                    )
                }
            } else {
                findUsagesAndCheckResults(
                    mainFileText,
                    prefixForCheck,
                    rootPath,
                    caretElement,
                    options,
                    project,
                    platform = testPlatform,
                    alwaysAppendFileName = false,
                    testType = executionTestType,
                    javaNamesMap = javaNamesMap,
                    ignoreLog = ignoreLog
                )
            }
        }

        assertTrue(wasExecuted, "'executionWrapper' must call findUsageTest")
    } finally {
        withContext(Dispatchers.EDT) {
            fixtureClasses.forEach { TestFixtureExtension.unloadFixture(it) }
        }
    }
}

private val SUPPORTED_EXTENSIONS = setOf("kt", "kts", "java", "xml", "properties", "txt", "groovy")

private fun getUsageAdapters(
    filters: Collection<(UsageInfo2UsageAdapter) -> Boolean>,
    usageInfos: Collection<UsageInfo>
): Collection<UsageInfo2UsageAdapter> = usageInfos
    .map(::UsageInfo2UsageAdapter)
    .onEach { it.updateCachedPresentation() }
    .filter { usageAdapter -> filters.all { it(usageAdapter) } }

private fun getUsageType(element: PsiElement?): UsageType? {
    if (element == null) return null

    if (element.getNonStrictParentOfType<PsiComment>() != null) {
        return UsageType.COMMENT_USAGE
    }

    return UsageTypeProvider.EP_NAME.extensionList.firstNotNullOfOrNull { it.getUsageType(element) } ?: UsageType.UNCLASSIFIED
}

private fun <T> instantiateClasses(
    mainFileText: String, directive: String, mapper: (Any) -> T = {
        @Suppress("UNCHECKED_CAST")
        it as T
    }
): Collection<T> =
    InTextDirectivesUtils.findLinesWithPrefixesRemoved(mainFileText, directive).map {
        try {
            val declaredConstructor = Class.forName(it).getDeclaredConstructor()
            declaredConstructor.isAccessible = true
            mapper(declaredConstructor.newInstance())
        } catch (_: Throwable) {
            mapper(Class.forName(it).kotlin.objectInstance as Any)
        }
    }

/**
 * Finds the usages of [caretElement] with [findUsages], and compares their presentation with the `<prefix>results.txt` file in [rootPath].
 * The filtering and grouping directives of [mainFileText] select the usages and their groups.
 * The usage presentation runs in a read action.
 */
@TestOnly
internal suspend fun <T : PsiElement> findUsagesAndCheckResults(
    mainFileText: String,
    prefix: String,
    rootPath: String,
    caretElement: T,
    options: FindUsagesOptions?,
    project: Project,
    platform: KMPTestPlatform = KMPTestPlatform.Unspecified,
    alwaysAppendFileName: Boolean = false,
    testType: FindUsageTestType = FindUsageTestType.DEFAULT,
    javaNamesMap: Map<String, String>? = null,
    ignoreLog: Boolean = false,
    additionalErrorMessage: String = "",
) {
    val highlightingMode = InTextDirectivesUtils.isDirectiveDefined(mainFileText, "// HIGHLIGHTING")
    val restrictToUseScope = InTextDirectivesUtils.isDirectiveDefined(mainFileText, "// RESTRICT_TO_USE_SCOPE")

    var log: String? = null
    val logList = LinkedHashSet<String>()
    val usageInfos = try {
        if (ExpressionsOfTypeProcessor.mode !== ExpressionsOfTypeProcessor.Mode.ALWAYS_PLAIN) {
            ExpressionsOfTypeProcessor.testLog = logList
        }

        if (InTextDirectivesUtils.isDirectiveDefined(mainFileText, "// PLAIN_WHEN_NEEDED")) {
            ExpressionsOfTypeProcessor.mode = ExpressionsOfTypeProcessor.Mode.PLAIN_WHEN_NEEDED
        }

        val searchSuperDeclaration =
            InTextDirectivesUtils.findLinesWithPrefixesRemoved(mainFileText, "$CHECK_SUPER_METHODS_YES_NO_DIALOG:").firstOrNull() != "no"

        findUsages(
            caretElement, options, highlightingMode, project, searchSuperDeclaration, testType, restrictToUseScope,
            restrictToProjectScope = InTextDirectivesUtils.isDirectiveDefined(mainFileText, "// SEARCH_IN_PROJECT")
        )
    } finally {
        ExpressionsOfTypeProcessor.testLog = null
        if (logList.size > 0) {
            log = logList.sorted().joinToString("\n")
        }

        ExpressionsOfTypeProcessor.mode = ExpressionsOfTypeProcessor.Mode.ALWAYS_SMART
    }

    val importFilteringRules: List<(UsageInfo2UsageAdapter) -> Boolean> =
        instantiateClasses<ImportFilteringRule>(mainFileText, "// FILTERING_RULES: ")
            .map { rule -> { usageInfo -> rule.isVisible(usageInfo) } }
    val filteringRules: List<(UsageInfo2UsageAdapter) -> Boolean> =
        instantiateClasses<UsageFilteringRule>(mainFileText, "// USAGE_FILTERING_RULES: ")
            .map { rule -> { usageInfo -> rule.isVisible(usageInfo, emptyArray()) } }

    val groupingRules =
        instantiateClasses<UsageGroupingRule>(mainFileText, "// GROUPING_RULES: ") {
            (it as? UsageGroupingRule) ?: (it as? FileStructureGroupRuleProvider)?.getUsageGroupingRule(project)
            ?: error("UsageGroupingRule is expected, actual is ${it.javaClass.name}")
        }

    val finalUsages = readAction {
        val filteredUsages = getUsageAdapters(filteringRules + importFilteringRules, usageInfos)

        val usageFiles = filteredUsages.map { it.file.name }.distinct()
        val appendFileName = alwaysAppendFileName || usageFiles.size > 1

        val convertToString: (UsageInfo2UsageAdapter) -> String = { usageAdapter ->
            var groupAsString = groupingRules.joinToString(", ") { it.groupUsage(usageAdapter)?.presentableGroupText ?: "" }
            if (groupAsString.isNotEmpty()) {
                groupAsString = "($groupAsString) "
            }

            val usageType = getUsageType(usageAdapter.element)

            val usageTypeAsString = usageType?.toString() ?: "null"

            val usageChunks = ArrayList<TextChunk>()
            usageChunks.addAll(usageAdapter.presentation.text.asList())
            if (usageChunks.isNotEmpty()) {
                usageChunks[1] = TextChunk(usageChunks[1].attributes, usageChunks[1].text.trimIndent())
            }
            usageChunks.add(1, TextChunk(TextAttributes(), " ")) // add space after line number

            buildString {
                if (appendFileName) {
                    append("[").append(usageAdapter.file.name.let { javaNamesMap?.get(it) ?: it }).append("] ")
                }
                append(usageTypeAsString)
                append(" ")
                append(groupAsString)
                append(usageChunks.joinToString(""))
            }
        }

        filteredUsages.map(convertToString).sorted()
    }

    var results = File(rootPath, prefix + "results.txt")
    if (testType.isFir) {
        val firResults = File(rootPath, prefix + "fir.results.txt")
        if (firResults.exists()) {
            results = firResults
        }
    }
    results = KMPTest.withPlatformExtension(results.toPath(), platform).toFile()

    KotlinTestUtils.assertEqualsToFile("${testType.name} $additionalErrorMessage", results, finalUsages.joinToString("\n"))

    if (log != null && !ignoreLog) {
        KotlinTestUtils.assertEqualsToFile(testType.name, File(rootPath, prefix + "log"), log)

        // if log is empty then compare results with plain search
        try {
            ExpressionsOfTypeProcessor.mode = ExpressionsOfTypeProcessor.Mode.ALWAYS_PLAIN

            findUsagesAndCheckResults(
                mainFileText,
                prefix,
                rootPath,
                caretElement,
                options,
                project,
                platform,
                alwaysAppendFileName = false,
                testType,
                javaNamesMap,
            )
        } finally {
            ExpressionsOfTypeProcessor.mode = ExpressionsOfTypeProcessor.Mode.ALWAYS_SMART
        }
    }
}

/**
 * Finds the usages of [targetElement] with the find usages handler of the element, as the Find Usages action does.
 *
 * The handler, the options and the elements of the search come from the EDT, because the handler can ask the user
 * about the base declarations there. The search runs in a modal task with a progress indicator.
 * Off the EDT, the task runs on the calling thread. The search stops after 10 seconds.
 */
@TestOnly
suspend fun findUsages(
    targetElement: PsiElement,
    options: FindUsagesOptions?,
    highlightingMode: Boolean,
    project: Project,
    searchSuperDeclaration: Boolean = true,
    testType: FindUsageTestType = FindUsageTestType.DEFAULT,
    restrictToUseScope: Boolean = false,
    restrictToProjectScope: Boolean = false,
): Collection<UsageInfo> {
    try {
        val (handler, searchOptions, psiElements) = withContext(Dispatchers.EDT) {
            val handler: FindUsagesHandler = if (targetElement is PsiMember)
                JavaFindUsagesHandler(targetElement, JavaFindUsagesHandlerFactory(project))
            else {
                if (!searchSuperDeclaration) {
                    setDialogsResult(CHECK_SUPER_METHODS_YES_NO_DIALOG, Messages.NO)
                }

                val findManagerImpl = FindManager.getInstance(project) as FindManagerImpl
                findManagerImpl.findUsagesManager.getFindUsagesHandler(targetElement, false)
                    ?: error("Cannot find handler for: $targetElement")
            }

            val searchOptions = options ?: handler.getFindUsagesOptions(null)

            handler.getFindUsagesOptions(null).let {
                if (it is KotlinFunctionFindUsagesOptions) it.isSearchForBaseMethod = searchSuperDeclaration
                else if (it is KotlinPropertyFindUsagesOptions) {
                    it.isSearchForBaseAccessors = searchSuperDeclaration
                    it.isSearchInOverridingMethods =
                        if (searchOptions is KotlinPropertyFindUsagesOptions) searchOptions.isSearchInOverridingMethods else false
                }
            }

            searchOptions.searchScope = when {
                restrictToUseScope -> targetElement.useScope
                restrictToProjectScope -> GlobalSearchScope.projectScope(project)
                else -> GlobalSearchScope.allScope(project)
            }
            Triple(handler, searchOptions, handler.primaryElements + handler.secondaryElements)
        }

        val processor = CommonProcessors.CollectProcessor<UsageInfo>()
        for (psiElement in psiElements) {
            if (highlightingMode) {
                if (testType.isFir) {
                    ProgressManager.getInstance().run(
                        object : Task.Modal(project, "", false) {
                            override fun run(indicator: ProgressIndicator) {
                                project.runReadActionInSmartMode {
                                    for (reference in handler.findReferencesToHighlight(psiElement, searchOptions.searchScope)) {
                                        processor.process(UsageInfo(reference))
                                    }
                                }
                            }
                        },
                    )
                } else {
                    project.runReadActionInSmartMode {
                        for (reference in handler.findReferencesToHighlight(psiElement, searchOptions.searchScope)) {
                            processor.process(UsageInfo(reference))
                        }
                    }
                }
            } else {
                ProgressManager.getInstance().run(
                    object : Task.Modal(project, "", false) {
                        override fun run(indicator: ProgressIndicator) {
                            val currentThread = Thread.currentThread()
                            val thread = object : Thread("waiter") {
                                override fun run() {
                                    try {
                                        sleep(10000)
                                        if (!indicator.isCanceled) {

                                            val logger = Logger.getInstance(FindUsageTestType::class.java)
                                            logger.debug("Find usages are cancelled by timeout with the thread dump:")
                                            val stackTrace = StringWriter()
                                            ThreadDumper.dumpCallStack(currentThread, stackTrace, currentThread.stackTrace)
                                            logger.debug(stackTrace.toString())

                                            indicator.cancel()
                                        }
                                    } catch (_: InterruptedException) {
                                        //ignore, all good
                                    }
                                }
                            }
                            thread.start()
                            runReadAction {
                                handler.processElementUsages(psiElement, processor, searchOptions)
                            }
                            thread.interrupt()
                        }
                    },
                )
            }
        }

        return processor.results
    } finally {
        clearDialogsResults()
    }
}
