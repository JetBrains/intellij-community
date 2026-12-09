// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.completion.test

import com.google.common.collect.ImmutableList
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.ui.JBColor
import com.intellij.ui.icons.RowIcon
import com.intellij.util.ArrayUtil
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.util.module
import org.jetbrains.kotlin.idea.completion.KOTLIN_CAST_REQUIRED_COLOR
import org.jetbrains.kotlin.idea.test.AstAccessControl
import org.jetbrains.kotlin.idea.test.kmp.KMPTestPlatform
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.isJs
import org.jetbrains.kotlin.platform.js.JsPlatforms
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.platform.jvm.isJvm
import org.jetbrains.kotlin.platform.konan.isNative
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import javax.swing.Icon

/**
 * Extract a number of statements about completion from the given text. Those statements
 * should be asserted during test execution.
 */
object ExpectedCompletionUtils {

    class CompletionProposal {
        private val map: Map<String, String?>

        constructor(source: CompletionProposal, filter: (String, String?) -> Boolean) {
            map = source.map.filter { filter(it.key, it.value) }
        }

        constructor(lookupString: String) {
            map = mapOf(LOOKUP_STRING to lookupString)
        }

        constructor(map: MutableMap<String, String?>) {
            this.map = map
            for (key in map.keys) {
                if (key !in validKeys) {
                    throw RuntimeException("Invalid key '$key'")
                }
            }
        }

        constructor(json: JsonObject) {
            map = HashMap()
            for (entry in json.entrySet()) {
                val key = entry.key
                if (key !in validKeys) {
                    throw RuntimeException("Invalid json property '$key'")
                }
                val value = entry.value
                map.put(key, if (value !is JsonNull) value.asString else null)
            }
        }

        operator fun get(key: String): String? = map[key]

        fun matches(expectedProposal: CompletionProposal): Boolean {
            return expectedProposal.map.entries.all { expected ->
                expected.value == map[expected.key]
            }
        }

        override fun toString(): String {
            val jsonObject = JsonObject()
            for ((key, value) in map) {
                jsonObject.addProperty(key, value)
            }
            return jsonObject.toString()
        }

        companion object {
            const val LOOKUP_STRING: String = "lookupString"
            const val ALL_LOOKUP_STRINGS: String = "allLookupStrings"
            const val PRESENTATION_ITEM_TEXT: String = "itemText"
            const val PRESENTATION_ICON: String = "icon"
            const val PRESENTATION_TYPE_TEXT: String = "typeText"
            const val PRESENTATION_TAIL_TEXT: String = "tailText"
            const val PRESENTATION_TEXT_ATTRIBUTES: String = "attributes"
            const val MODULE_NAME: String = "module"
            val validKeys: Set<String> = setOf(
                LOOKUP_STRING, ALL_LOOKUP_STRINGS, PRESENTATION_ITEM_TEXT, PRESENTATION_ICON, PRESENTATION_TYPE_TEXT,
                PRESENTATION_TAIL_TEXT, PRESENTATION_TEXT_ATTRIBUTES, MODULE_NAME
            )
        }
    }

    private val UNSUPPORTED_PLATFORM_MESSAGE =
        "Only ${JvmPlatforms.unspecifiedJvmPlatform} and ${JsPlatforms.defaultJsPlatform} platforms are supported"

    private const val EXIST_LINE_PREFIX = "EXIST:"

    private const val ABSENT_LINE_PREFIX = "ABSENT:"
    private const val ABSENT_JS_LINE_PREFIX = "ABSENT_JS:"
    private const val ABSENT_JAVA_LINE_PREFIX = "ABSENT_JAVA:"
    private const val ABSENT_NATIVE_LINE_PREFIX = "ABSENT_NATIVE:"
    private const val ABSENT_COMMON_LINE_PREFIX = "ABSENT_COMMON:"

    private const val EXIST_JAVA_ONLY_LINE_PREFIX = "EXIST_JAVA_ONLY:"
    private const val EXIST_JS_ONLY_LINE_PREFIX = "EXIST_JS_ONLY:"
    private const val EXIST_NATIVE_ONLY_LINE_PREFIX = "EXIST_NATIVE_ONLY:"
    private const val EXIST_COMMON_ONLY_LINE_PREFIX = "EXIST_COMMON_ONLY:"

    val EXISTS_PLATFORM_PREFIXES = listOf(
        EXIST_JAVA_ONLY_LINE_PREFIX,
        EXIST_JS_ONLY_LINE_PREFIX,
        EXIST_NATIVE_ONLY_LINE_PREFIX,
        EXIST_COMMON_ONLY_LINE_PREFIX,
    )

    private const val NUMBER_LINE_PREFIX = "NUMBER:"
    private const val NUMBER_JS_LINE_PREFIX = "NUMBER_JS:"
    private const val NUMBER_JAVA_LINE_PREFIX = "NUMBER_JAVA:"
    private const val NUMBER_NATIVE_LINE_PREFIX = "NUMBER_NATIVE:"
    private const val NUMBER_COMMON_LINE_PREFIX = "NUMBER_COMMON:"

    private const val NOTHING_ELSE_PREFIX = "NOTHING_ELSE"
    private const val RUN_HIGHLIGHTING_BEFORE_PREFIX = "RUN_HIGHLIGHTING_BEFORE"

    private const val INVOCATION_COUNT_PREFIX = "INVOCATION_COUNT:"
    private const val WITH_LIVE_TEMPLATES = "WITH_LIVE_TEMPLATES"
    private const val WITH_ORDER_PREFIX = "WITH_ORDER"
    private const val AUTOCOMPLETE_SETTING_PREFIX = "AUTOCOMPLETE_SETTING:"

    const val RUNTIME_TYPE: String = "RUNTIME_TYPE:"

    const val BLOCK_CODE_FRAGMENT = "BLOCK_CODE_FRAGMENT"

    private const val COMPLETION_TYPE_PREFIX = "COMPLETION_TYPE:"

    val KNOWN_PREFIXES: List<String> = ImmutableList.of(
        "REGISTRY:",
        "LANGUAGE_VERSION:",
        EXIST_LINE_PREFIX,
        ABSENT_LINE_PREFIX,
        ABSENT_JS_LINE_PREFIX,
        ABSENT_JAVA_LINE_PREFIX,
        ABSENT_NATIVE_LINE_PREFIX,
        ABSENT_COMMON_LINE_PREFIX,
        EXIST_JAVA_ONLY_LINE_PREFIX,
        EXIST_JS_ONLY_LINE_PREFIX,
        EXIST_NATIVE_ONLY_LINE_PREFIX,
        EXIST_COMMON_ONLY_LINE_PREFIX,
        NUMBER_LINE_PREFIX,
        NUMBER_JS_LINE_PREFIX,
        NUMBER_JAVA_LINE_PREFIX,
        NUMBER_NATIVE_LINE_PREFIX,
        NUMBER_COMMON_LINE_PREFIX,
        INVOCATION_COUNT_PREFIX,
        WITH_LIVE_TEMPLATES,
        WITH_ORDER_PREFIX,
        AUTOCOMPLETE_SETTING_PREFIX,
        NOTHING_ELSE_PREFIX,
        RUN_HIGHLIGHTING_BEFORE_PREFIX,
        RUNTIME_TYPE,
        COMPLETION_TYPE_PREFIX,
        BLOCK_CODE_FRAGMENT,
        AstAccessControl.ALLOW_AST_ACCESS_DIRECTIVE,
        IgnoreTests.DIRECTIVES.FIR_COMPARISON,
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        IgnoreTests.DIRECTIVES.FIR_IDENTICAL,
        IgnoreTests.DIRECTIVES.FIR_COMPARISON_MULTILINE_COMMENT,
    ) + KMPTestPlatform.entries.map { "// IGNORE_PLATFORM_${it.directiveName}:" }

    fun itemsShouldExist(fileText: String, platform: TargetPlatform?): Array<CompletionProposal> = when {
        platform.isJvm() -> processProposalAssertions(fileText, EXIST_LINE_PREFIX, EXIST_JAVA_ONLY_LINE_PREFIX)
        platform.isJs() -> processProposalAssertions(fileText, EXIST_LINE_PREFIX, EXIST_JS_ONLY_LINE_PREFIX)
        platform.isNative() -> processProposalAssertions(fileText, EXIST_LINE_PREFIX, EXIST_NATIVE_ONLY_LINE_PREFIX)
        platform == null -> processProposalAssertions(fileText, EXIST_LINE_PREFIX)
        else -> processProposalAssertions(fileText, EXIST_LINE_PREFIX, EXIST_COMMON_ONLY_LINE_PREFIX)
    }

    fun itemsShouldAbsent(fileText: String, platform: TargetPlatform?): Array<CompletionProposal> {
        return when {
            platform.isJvm() -> processProposalAssertions(
                fileText,
                ABSENT_LINE_PREFIX,
                ABSENT_JAVA_LINE_PREFIX,
                *(EXISTS_PLATFORM_PREFIXES - EXIST_JAVA_ONLY_LINE_PREFIX).toTypedArray()
            ).filterOutAllowList(fileText, EXIST_JAVA_ONLY_LINE_PREFIX)

            platform.isJs() -> processProposalAssertions(
                fileText,
                ABSENT_LINE_PREFIX,
                ABSENT_JS_LINE_PREFIX,
                *(EXISTS_PLATFORM_PREFIXES - EXIST_JS_ONLY_LINE_PREFIX).toTypedArray()
            ).filterOutAllowList(fileText, EXIST_JS_ONLY_LINE_PREFIX)

            platform.isNative() -> processProposalAssertions(
                fileText,
                ABSENT_LINE_PREFIX,
                ABSENT_NATIVE_LINE_PREFIX,
                *(EXISTS_PLATFORM_PREFIXES - EXIST_NATIVE_ONLY_LINE_PREFIX).toTypedArray()
            ).filterOutAllowList(fileText, EXIST_NATIVE_ONLY_LINE_PREFIX)

            platform == null -> processProposalAssertions(fileText, ABSENT_LINE_PREFIX)
            else -> processProposalAssertions(
                fileText,
                ABSENT_LINE_PREFIX,
                ABSENT_COMMON_LINE_PREFIX,
                *(EXISTS_PLATFORM_PREFIXES - EXIST_COMMON_ONLY_LINE_PREFIX).toTypedArray()
            ).filterOutAllowList(fileText, EXIST_COMMON_ONLY_LINE_PREFIX)
        }
    }

    fun processProposalAssertions(fileText: String, vararg prefixes: String): Array<CompletionProposal> {
        val proposals = ArrayList<CompletionProposal>()
        for (proposalStr in InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, *prefixes)) {
            if (proposalStr.startsWith("{")) {
                val json: JsonElement? = try {
                    JsonParser.parseString(proposalStr)
                } catch (t: Throwable) {
                    throw RuntimeException("Error parsing '$proposalStr'", t)
                }
                proposals.add(CompletionProposal(json as JsonObject))
            } else if (proposalStr.startsWith("\"") && proposalStr.endsWith("\"")) {
                proposals.add(CompletionProposal(proposalStr.substring(1, proposalStr.length - 1)))
            } else {
                for (item in proposalStr.split(",")) {
                    proposals.add(CompletionProposal(item.trim()))
                }
            }
        }

        return ArrayUtil.toObjectArray(proposals, CompletionProposal::class.java)
    }

    private fun Array<CompletionProposal>.filterOutAllowList(fileText: String, vararg prefixes: String): Array<CompletionProposal> {
        if (prefixes.isEmpty()) return this
        val allowProposals = processProposalAssertions(fileText, *prefixes)
        return toMutableList().apply {
            for (allow in allowProposals) {
                removeIf { allow.matches(it) || it.matches(allow) }
            }
        }.toTypedArray()
    }

    fun getExpectedNumber(fileText: String, platform: TargetPlatform?): Int? = when {
        platform == null -> InTextDirectivesUtils.getPrefixedInt(fileText, NUMBER_LINE_PREFIX)
        platform.isJvm() -> getPlatformExpectedNumber(fileText, NUMBER_JAVA_LINE_PREFIX)
        platform.isJs() -> getPlatformExpectedNumber(fileText, NUMBER_JS_LINE_PREFIX)
        platform.isNative() -> getPlatformExpectedNumber(fileText, NUMBER_NATIVE_LINE_PREFIX)
        else -> getPlatformExpectedNumber(fileText, NUMBER_COMMON_LINE_PREFIX)
    }

    fun isNothingElseExpected(fileText: String): Boolean =
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, NOTHING_ELSE_PREFIX).isNotEmpty()

    fun shouldRunHighlightingBeforeCompletion(fileText: String): Boolean =
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, RUN_HIGHLIGHTING_BEFORE_PREFIX).isNotEmpty()

    fun getInvocationCount(fileText: String): Int? = InTextDirectivesUtils.getPrefixedInt(fileText, INVOCATION_COUNT_PREFIX)

    fun getCompletionType(fileText: String): CompletionType? =
        when (val completionTypeString = InTextDirectivesUtils.findStringWithPrefixes(fileText, COMPLETION_TYPE_PREFIX)) {
            "BASIC" -> CompletionType.BASIC
            "SMART" -> CompletionType.SMART
            null -> null
            else -> error("Unknown completion type: $completionTypeString")
        }

    fun getAutocompleteSetting(fileText: String): Boolean? = InTextDirectivesUtils.getPrefixedBoolean(fileText, AUTOCOMPLETE_SETTING_PREFIX)

    fun isWithLiveTemplates(fileText: String): Boolean =
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, WITH_LIVE_TEMPLATES).isNotEmpty()

    fun isWithOrder(fileText: String): Boolean =
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, WITH_ORDER_PREFIX).isNotEmpty()

    fun assertDirectivesValid(fileText: String, additionalValidDirectives: Collection<String> = emptyList()) {
        InTextDirectivesUtils.assertHasUnknownPrefixes(fileText, KNOWN_PREFIXES + additionalValidDirectives)
    }

    fun assertContainsRenderedItems(
        expected: Array<CompletionProposal>,
        items: Array<LookupElement>,
        checkOrder: Boolean,
        nothingElse: Boolean,
    ) {
        val itemsInformation = getItemsInformation(items)
        val allItemsString = listToString(itemsInformation)

        val leftItems = if (nothingElse) LinkedHashSet(itemsInformation) else null

        var indexOfPrevious = Integer.MIN_VALUE

        for (expectedProposal in expected) {
            var isFound = false

            for (index in itemsInformation.indices) {
                val proposal = itemsInformation[index]

                if (proposal.matches(expectedProposal)) {
                    isFound = true

                    assertTrue(
                        !checkOrder || index > indexOfPrevious,
                        "Invalid order of existent elements in $allItemsString"
                    )
                    indexOfPrevious = index

                    leftItems?.remove(proposal)

                    break
                }
            }

            if (!isFound) {
                if (allItemsString.isEmpty()) {
                    throw AssertionError("Completion is empty but $expectedProposal is expected")
                } else {
                    var closeMatchWithoutIcon: CompletionProposal? = null
                    for (index in itemsInformation.indices) {
                        val proposal = itemsInformation[index]

                        val candidate = CompletionProposal(expectedProposal) { k, _ -> k != CompletionProposal.PRESENTATION_ICON }
                        if (proposal.matches(candidate)) {
                            closeMatchWithoutIcon = proposal
                            break
                        }
                    }

                    if (closeMatchWithoutIcon == null) {
                        throw AssertionError("Expected $expectedProposal not found in:\n$allItemsString")
                    } else {
                        throw AssertionError("Missed ${CompletionProposal.PRESENTATION_ICON}:\"${closeMatchWithoutIcon[CompletionProposal.PRESENTATION_ICON]}\" in $expectedProposal")
                    }
                }
            }
        }

        if (!leftItems.isNullOrEmpty()) {
            throw AssertionError("No items not mentioned in EXIST directives expected but some found:\n" + listToString(leftItems))
        }
    }

    private fun getPlatformExpectedNumber(fileText: String, platformNumberPrefix: String): Int? {
        val prefixedInt = InTextDirectivesUtils.getPrefixedInt(fileText, platformNumberPrefix)
        if (prefixedInt != null) {
            assertNull(
                InTextDirectivesUtils.getPrefixedInt(fileText, NUMBER_LINE_PREFIX),
                "There shouldn't be $NUMBER_LINE_PREFIX and $platformNumberPrefix prefixes set in same time"
            )
            return prefixedInt
        }

        return InTextDirectivesUtils.getPrefixedInt(fileText, NUMBER_LINE_PREFIX)
    }

    fun assertNotContainsRenderedItems(unexpected: Array<CompletionProposal>, items: Array<LookupElement>) {
        val itemsInformation = getItemsInformation(items)
        val allItemsString = listToString(itemsInformation)

        for (unexpectedProposal in unexpected) {
            for (proposal in itemsInformation) {
                assertFalse(
                    proposal.matches(unexpectedProposal),
                    "Unexpected '$unexpectedProposal' presented in\n$allItemsString"
                )
            }
        }
    }

    fun getItemsInformation(items: Array<LookupElement>): List<CompletionProposal> {
        val presentation = LookupElementPresentation()

        val result = ArrayList<CompletionProposal>(items.size)
        for (item in items) {
            item.renderElement(presentation)

            val map = HashMap<String, String?>()
            map[CompletionProposal.LOOKUP_STRING] = item.lookupString

            map[CompletionProposal.ALL_LOOKUP_STRINGS] = item.allLookupStrings.sorted().joinToString()

            presentation.itemText?.let {
                map[CompletionProposal.PRESENTATION_ITEM_TEXT] = it
                map[CompletionProposal.PRESENTATION_TEXT_ATTRIBUTES] = textAttributes(presentation)
            }
            presentation.typeText?.let { map[CompletionProposal.PRESENTATION_TYPE_TEXT] = it }
            presentation.icon?.let { map[CompletionProposal.PRESENTATION_ICON] =
                iconToString(it)
            }
            presentation.tailText?.let { map[CompletionProposal.PRESENTATION_TAIL_TEXT] = it }
            item.moduleName?.let { map.put(CompletionProposal.MODULE_NAME, it) }

            result.add(CompletionProposal(map))
        }
        return result
    }

    private fun iconToString(it: Icon): String {
        return ((it as? RowIcon)?.allIcons?.firstOrNull() ?: it).toString()
            //todo check how do we get not a dummy icon?
            .replace("nodes/property.svg", "Property")
    }

    private val LookupElement.moduleName: String?
        get() {
            return psiElement?.module?.name
        }

    private fun textAttributes(presentation: LookupElementPresentation): String {
        fun StringBuilder.appendAttribute(text: String) {
            if (this.isNotEmpty()) {
                append(' ')
            }
            append(text)
        }

        return buildString {
            if (presentation.isItemTextBold) {
                appendAttribute("bold")
            }

            if (presentation.isItemTextUnderlined) {
                appendAttribute("underlined")
            }

            when (val foreground = presentation.itemTextForeground) {
                JBColor.RED -> appendAttribute("red")
                JBColor.foreground() -> {}
                else -> {
                    assert(foreground == KOTLIN_CAST_REQUIRED_COLOR)
                    appendAttribute("grayed")
                }
            }

            if (presentation.isStrikeout) {
                appendAttribute("strikeout")
            }
        }
    }

    fun listToString(items: Collection<CompletionProposal>): String = items.joinToString("\n")
}
