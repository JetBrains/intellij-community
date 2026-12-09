// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.test.handlers

import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.generation.OverrideImplementsAnnotationsFilter
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupElementRenderer
import com.intellij.codeInsight.lookup.LookupEvent
import com.intellij.codeInsight.lookup.LookupFocusDegree
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.completion.test.ExpectedCompletionUtils
import org.jetbrains.kotlin.idea.completion.test.addCharacterCodingException
import org.jetbrains.kotlin.idea.completion.test.configureByFilesWithSuffixes
import org.jetbrains.kotlin.idea.completion.test.testWithAutoCompleteSetting
import org.jetbrains.kotlin.idea.formatter.kotlinCommonSettings
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.test.utils.withExtension
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the completion handler test of a test data file on [fixture].
 *
 * The test completes at the caret, selects an item of the lookup, finishes the lookup with a completion char,
 * and compares the result with the `.after` file of the test.
 * The test file has a `<caret>` and these directives:
 * - `// INVOCATION_COUNT:` gives the invocation count of the completion. The default is 1.
 * - `// COMPLETION_TYPE:` gives the completion type. The default is [defaultCompletionType].
 * - `// ELEMENT:`, `// ELEMENT_TEXT:` and `// TAIL_TEXT:` select the item by its lookup string, item text and tail text.
 *   `// ELEMENT: *` selects the first item. Without these directives, the test selects no item.
 * - `// CHAR:` gives the completion char, and `// CHARS:` gives the chars that the test types before the completion char.
 *   The default is `\n`.
 * - `// TYPE_AFTER_COMPLETED:` gives the text that the test types after the completion.
 * - `// CODE_STYLE_SETTING: <name> = <value>` sets a Kotlin code style setting for the test.
 * - `// RETAIN_OVERRIDE_ANNOTATIONS:` gives the annotations that an override keeps.
 * - `// AUTOCOMPLETE_SETTING:` and the compiler option directives.
 *
 * [type] types a text into the editor of [fixture], for example while the analysis on the EDT is allowed.
 */
@TestOnly
class KotlinCompletionHandlerTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val defaultCompletionType: CompletionType,
    private val type: (String) -> Unit = { fixture.type(it) },
) {
    /**
     * Runs the test of [testFile], a file in the test data path of [fixture], unless the file has the `IGNORE_K2` directive.
     * A test with the directive must fail.
     * After a passed test, the test fails when the `.fir` file of the test and its `.after` file are the same as the original files.
     *
     * [configure] opens the test files in [fixture]. By default, it calls [configureByTestFiles].
     * [configure] runs off the EDT. The rest of the test runs in one EDT block,
     * because the lookup is a popup that lives on the EDT, and the code style and compiler option settings of the test
     * apply also to the compare with the `.after` file.
     */
    fun doTest(testFile: File, configure: suspend () -> Unit = { configureByTestFiles(testFile) }) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2, ".after") {
            timeoutRunBlocking(timeout = 1.minutes) {
                configure()
                test(testFile)
            }
            val extension = testFile.extension
            val k2Extension = IgnoreTests.FileExtension.FIR
            val originalAfterFile = testFile.withExtension("$extension.after")
            val firAfterFile = testFile.withExtension("$k2Extension.$extension.after")
            IgnoreTests.cleanUpIdenticalK2TestFile(
                testFile,
                k2Extension,
                additionalFileToMarkFirIdentical = originalAfterFile,
                additionalFileToDeleteIfIdentical = firAfterFile,
                additionalFilesToCompare = listOf(originalAfterFile to firAfterFile)
            )
        }
    }

    /**
     * Opens [testFile] and its `.dependency`, `.dependency.1` and `.dependency.2` files in [fixture].
     * It first adds the `java.nio.charset.CharacterCodingException` class, which the mock JDK 1.8 does not have.
     */
    fun configureByTestFiles(testFile: File) {
        fixture.addCharacterCodingException()
        fixture.configureByFilesWithSuffixes(testFile, File(fixture.testDataPath), ".dependency", ".dependency.1", ".dependency.2")
    }

    private suspend fun test(testFile: File) {
        val fileText = FileUtil.loadFile(testFile)
        val project = fixture.project
        val module = fixture.module
        withContext(Dispatchers.EDT) {
            configureCodeStyleAndRun(project) {
                val annotationsToRetain = InTextDirectivesUtils.findStringWithPrefixes(fileText, RETAIN_OVERRIDE_ANNOTATION_DIRECTIVE)
                if (annotationsToRetain != null) {
                    OverrideImplementsAnnotationsFilter.EP_NAME.point.registerExtension(
                        OverrideImplementsAnnotationsFilter { annotationsToRetain.split(',').toTypedArray() },
                        fixture.testRootDisposable
                    )
                }
                withCustomCompilerOptions(fileText, project, module) {
                    assertTrue(fileText.contains("<caret>"), "\"<caret>\" is missing in file \"$testFile\"")

                    val invocationCount = InTextDirectivesUtils.getPrefixedInt(fileText, INVOCATION_COUNT_PREFIX) ?: 1
                    val lookupString = InTextDirectivesUtils.findStringWithPrefixes(fileText, LOOKUP_STRING_PREFIX)
                    val itemText = InTextDirectivesUtils.findStringWithPrefixes(fileText, ELEMENT_TEXT_PREFIX)
                    val tailText = InTextDirectivesUtils.findStringWithPrefixes(fileText, TAIL_TEXT_PREFIX)
                    val completionChars = completionChars(fileText)
                    val typeAfterCompletion = InTextDirectivesUtils.findStringWithPrefixes(fileText, COMPLETION_TYPE_AFTER_COMPLETED_PREFIX)

                    val completionType = ExpectedCompletionUtils.getCompletionType(fileText) ?: defaultCompletionType

                    applyCodeStyleSettings(fileText)

                    completeAndCheck(
                        fileText,
                        completionType,
                        invocationCount,
                        lookupString,
                        itemText,
                        tailText,
                        completionChars,
                        testFile.name + ".after",
                        typeAfterCompletion = typeAfterCompletion,
                    )
                }
            }
        }
    }

    private fun applyCodeStyleSettings(fileText: String) {
        val codeStyleSettings = CodeStyle.getSettings(fixture.file)
        val kotlinStyleSettings = codeStyleSettings.kotlinCustomSettings
        val commonStyleSettings = codeStyleSettings.kotlinCommonSettings
        for (line in InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, CODE_STYLE_SETTING_PREFIX)) {
            val index = line.indexOf('=').takeIf { it >= 0 } ?: error("Invalid code style setting '$line': '=' expected")
            val settingName = line.substring(0, index).trim()
            val settingValue = line.substring(index + 1).trim()
            val (field, settings) = try {
                kotlinStyleSettings::class.java.getField(settingName) to kotlinStyleSettings
            } catch (_: NoSuchFieldException) {
                commonStyleSettings::class.java.getField(settingName) to commonStyleSettings
            }

            when (field.type.name) {
                "boolean" -> field.setBoolean(settings, settingValue.toBoolean())
                "int" -> field.setInt(settings, settingValue.toInt())
                else -> error("Unsupported setting type: ${field.type}")
            }
        }
    }

    /**
     * Types all [completionChars] except the last one, completes with [completionType] and [time] invocations,
     * and types [typeAfterCompletion]. When [lookupString], [itemText] or [tailText] is set, it selects the item
     * of [getExistentLookupElement] and finishes the lookup with the last char of [completionChars], see [selectLookupItem].
     * Then it compares the result with [afterFilePath] in the test data path.
     * [fileText] gives the `// AUTOCOMPLETE_SETTING:` directive.
     */
    @RequiresEdt
    fun completeAndCheck(
        fileText: String,
        completionType: CompletionType,
        time: Int,
        lookupString: String?,
        itemText: String?,
        tailText: String?,
        completionChars: String,
        afterFilePath: String,
        typeAfterCompletion: String? = null,
    ) {
        testWithAutoCompleteSetting(fileText) {
            for (idx in 0 until completionChars.length - 1) {
                type(completionChars[idx].toString())
            }

            fixture.complete(completionType, time)

            if (typeAfterCompletion != null) {
                type(typeAfterCompletion)
            }

            if (lookupString != null || itemText != null || tailText != null) {
                val item = getExistentLookupElement(fixture.project, lookupString, itemText, tailText)
                if (item != null) {
                    selectLookupItem(fixture, item, completionChars.last(), type)
                }
            }

            fixture.checkResultByFile(afterFilePath)
        }
    }

    private companion object {
        const val INVOCATION_COUNT_PREFIX = "INVOCATION_COUNT:"
        const val LOOKUP_STRING_PREFIX = "ELEMENT:"
        const val ELEMENT_TEXT_PREFIX = "ELEMENT_TEXT:"
        const val TAIL_TEXT_PREFIX = "TAIL_TEXT:"
        const val COMPLETION_TYPE_AFTER_COMPLETED_PREFIX = "TYPE_AFTER_COMPLETED:"
        const val CODE_STYLE_SETTING_PREFIX = "CODE_STYLE_SETTING:"
        const val RETAIN_OVERRIDE_ANNOTATION_DIRECTIVE = "RETAIN_OVERRIDE_ANNOTATIONS:"
    }
}

private const val COMPLETION_CHAR_PREFIX = "CHAR:"
private const val COMPLETION_CHARS_PREFIX = "CHARS:"

/**
 * Returns the chars of the `// CHAR:` or `// CHARS:` directive of [text], with `\n` and `\t` unescaped.
 * Without a directive, it returns `\n`.
 */
@TestOnly
fun completionChars(text: String): String {
    val char: String? = InTextDirectivesUtils.findStringWithPrefixes(text, COMPLETION_CHAR_PREFIX)
    val chars: String? = InTextDirectivesUtils.findStringWithPrefixes(text, COMPLETION_CHARS_PREFIX)
    return when (char) {
        null -> when (chars) {
            null -> "\n"
            else -> chars.replace("\\n", "\n").replace("\\t", "\t")
        }

        "\\n" -> "\n"
        "\\t" -> "\t"
        else -> char.single().toString()
    }
}

/**
 * Makes [item] the current item of the active lookup of [fixture], and finishes the lookup with [completionChar].
 * When [completionChar] is not a special completion char, the test types it with [type].
 * The selection does not change when [item] is already the current item, which the char filter tests need.
 */
@TestOnly
@RequiresEdt
fun selectLookupItem(
    fixture: JavaCodeInsightTestFixture,
    item: LookupElement?,
    completionChar: Char,
    type: (String) -> Unit = { fixture.type(it) },
) {
    val lookup = (fixture.lookup as LookupImpl)
    if (lookup.currentItem != item) { // do not touch selection if not changed - important for char filter tests
        lookup.currentItem = item
    }
    lookup.lookupFocusDegree = LookupFocusDegree.FOCUSED
    if (LookupEvent.isSpecialCompletionChar(completionChar)) {
        lookup.finishLookup(completionChar)
    } else {
        type(completionChar.toString())
    }
}

/**
 * Returns the item of the active lookup of [project] with [lookupString], [itemText] and [tailText].
 * A `null` value matches any item, and an empty [tailText] matches an item without a tail text.
 * The [lookupString] `*` returns the first item.
 * It returns `null` when no lookup is active, and fails when no item or more than one item matches.
 */
@TestOnly
@RequiresEdt
fun getExistentLookupElement(
    project: Project,
    lookupString: String?,
    itemText: String?,
    tailText: String?,
): LookupElement? {
    val lookup = LookupManager.getInstance(project)?.activeLookup as LookupImpl? ?: return null
    val items = lookup.items

    if (lookupString == "*") {
        assert(itemText == null)
        assert(tailText == null)
        return items.firstOrNull()
    }

    var foundElement: LookupElement? = null
    val presentation = LookupElementPresentation()
    for (lookupElement in items) {
        val lookupOk = if (lookupString != null) lookupElement.lookupString == lookupString else true

        if (lookupOk) {
            lookupElement.renderElement(presentation)

            timeoutRunBlocking {
                @Suppress("UNCHECKED_CAST")
                (lookupElement.expensiveRenderer as? LookupElementRenderer<LookupElement>)
                    ?.renderElement(lookupElement, presentation)
            }

            val textOk = if (itemText != null) {
                val itemItemText = presentation.itemText
                itemItemText != null && itemItemText == itemText
            } else {
                true
            }

            if (textOk) {
                val tailOk = if (tailText != null) {
                    val itemTailText = presentation.tailText
                    tailText.isEmpty() && itemTailText == null || itemTailText != null && itemTailText == tailText
                } else {
                    true
                }

                if (tailOk) {
                    if (foundElement != null) {
                        val dump = ExpectedCompletionUtils.listToString(
                            ExpectedCompletionUtils.getItemsInformation(
                                arrayOf(
                                    foundElement,
                                    lookupElement
                                )
                            )
                        )
                        throw AssertionError("Several elements satisfy to completion restrictions:\n$dump")
                    }

                    foundElement = lookupElement
                }
            }
        }
    }

    if (foundElement == null) {
        val dump = ExpectedCompletionUtils.listToString(ExpectedCompletionUtils.getItemsInformation(items.toTypedArray()))
        error("No element satisfy completion restrictions in:\n$dump")
    }
    return foundElement
}
