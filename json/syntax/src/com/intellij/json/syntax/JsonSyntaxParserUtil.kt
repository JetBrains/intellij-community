// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("JsonSyntaxParserUtil")

package com.intellij.json.syntax

import com.intellij.platform.syntax.CancellationProvider
import com.intellij.platform.syntax.SyntaxElementType
import com.intellij.platform.syntax.lexer.TokenList
import com.intellij.platform.syntax.parser.ProductionResult
import com.intellij.platform.syntax.parser.SyntaxTreeBuilder
import com.intellij.platform.syntax.parser.prepareProduction
import com.intellij.platform.syntax.util.log.logger
import com.intellij.platform.syntax.util.parser.SyntaxBuilderUtil.parseBlockLazy
import com.intellij.platform.syntax.util.runtime.SyntaxGeneratedParserRuntime
import com.intellij.platform.syntax.util.runtime.SyntaxRuntimeBundle
import kotlin.jvm.JvmName

fun consumeArrayContentIfTooDeep(runtime: SyntaxGeneratedParserRuntime, level: Int): Boolean =
  consumeContentIfTooDeep(runtime, level, "array", JsonSyntaxElementTypes.R_BRACKET)

fun consumeObjectContentIfTooDeep(runtime: SyntaxGeneratedParserRuntime, level: Int): Boolean =
  consumeContentIfTooDeep(runtime, level, "object", JsonSyntaxElementTypes.R_CURLY)

/**
 * The rule levels below the depth guard of a container that the parse can reach before the next guard.
 * One nested container adds up to 10 levels, and the recovery of an item adds 4 more.
 * So the guard fires before a rule between two guards reaches the recursion limit of the runtime.
 */
private const val CONTENT_DEPTH_MARGIN = 16

/** if the current tree structure is too deep, consume the content in a flat way with an error */
@Suppress("SameReturnValue")
private fun consumeContentIfTooDeep(
  runtime: SyntaxGeneratedParserRuntime,
  level: Int,
  name: String,
  closingToken: SyntaxElementType,
): Boolean {
  if (level + CONTENT_DEPTH_MARGIN < runtime.maxRecursionDepth) {
    return true
  }

  val builder = runtime.syntaxBuilder
  builder.error(SyntaxRuntimeBundle.message("parsing.error.maximum.recursion.level.reached.in", runtime.maxRecursionDepth, name))

  while (builder.tokenType != closingToken && builder.tokenType != null) {
    builder.advanceLexer()
  }

  return true
}

internal fun leftoverErrorInObject(runtime: SyntaxGeneratedParserRuntime, level: Int): Boolean =
  reportLeftoverError(runtime, "parsing.error.leftover.in.object")

internal fun leftoverErrorInArray(runtime: SyntaxGeneratedParserRuntime, level: Int): Boolean =
  reportLeftoverError(runtime, "parsing.error.leftover.in.array")

/**
 * Takes a comma with no item before it, for example a doubled comma, as an error element around the comma only.
 * So the items after it parse as items. The position is a safe point, as the start of an item.
 * The rule fails without a side effect at any other token, and it adds no expected token to the error messages.
 */
fun strayComma(runtime: SyntaxGeneratedParserRuntime, level: Int): Boolean {
  val b = runtime.syntaxBuilder
  if (b.tokenType != JsonSyntaxElementTypes.COMMA) return false
  b.markSafePoint()
  val marker = b.mark()
  b.advanceLexer()
  marker.error(SyntaxRuntimeBundle.message("parsing.error.unexpected", ","))
  return true
}

/**
 * Marks a safe point at the closing brace of an object or at the end of the text, after the items.
 * The parser reaches the closing brace in the item state, so a range of items can end at it.
 * A leftover value is no safe point. In an array, it has the type of an item.
 * A range that ends at it would keep the old items after it as items, while a full parse makes them leftovers.
 */
fun markSafePointAtObjectEnd(runtime: SyntaxGeneratedParserRuntime, level: Int): Boolean =
  markSafePointAtEnd(runtime, JsonSyntaxElementTypes.R_CURLY)

/** Marks a safe point at the closing bracket of an array or at the end of the text, see [markSafePointAtObjectEnd]. */
fun markSafePointAtArrayEnd(runtime: SyntaxGeneratedParserRuntime, level: Int): Boolean =
  markSafePointAtEnd(runtime, JsonSyntaxElementTypes.R_BRACKET)

@Suppress("SameReturnValue")
private fun markSafePointAtEnd(runtime: SyntaxGeneratedParserRuntime, closingToken: SyntaxElementType): Boolean {
  val b = runtime.syntaxBuilder
  val tokenType = b.tokenType
  if (tokenType == null || tokenType == closingToken) b.markSafePoint()
  return true
}

private fun reportLeftoverError(runtime: SyntaxGeneratedParserRuntime, messageKey: String): Boolean {
  val b = runtime.syntaxBuilder
  val currentToken = requireNotNull(b.tokenType) { "this function must not be called at EOF" }
  b.error(SyntaxRuntimeBundle.message(messageKey, currentToken))
  return true
}

fun shallowParseObject(s: SyntaxGeneratedParserRuntime, l: Int): Boolean {
  if (JsonLazyParsing) {
    return s.syntaxBuilder.parseBlockLazy(
      leftBrace = JsonSyntaxElementTypes.L_CURLY,
      rightBrace = JsonSyntaxElementTypes.R_CURLY,
      codeBlock = JsonSyntaxElementTypes.OBJECT
    ) != null
  }
  else {
    return JsonSyntaxParser.object__(s, l)
  }
}

fun shallowParseArray(s: SyntaxGeneratedParserRuntime, l: Int): Boolean {
  if (JsonLazyParsing) {
    return s.syntaxBuilder.parseBlockLazy(
      leftBrace = JsonSyntaxElementTypes.L_BRACKET,
      rightBrace = JsonSyntaxElementTypes.R_BRACKET,
      codeBlock = JsonSyntaxElementTypes.ARRAY
    ) != null
  }
  else {
    return JsonSyntaxParser.array(s, l)
  }
}

/** Checks that [tokenList] is one object with correctly nested braces and brackets. */
fun isObjectReparseable(tokenList: TokenList, cancellationProvider: CancellationProvider): Boolean =
  isJsonBlock(tokenList, JsonSyntaxElementTypes.L_CURLY, cancellationProvider)

/** Checks that [tokenList] is one array with correctly nested braces and brackets. */
fun isArrayReparseable(tokenList: TokenList, cancellationProvider: CancellationProvider): Boolean =
  isJsonBlock(tokenList, JsonSyntaxElementTypes.L_BRACKET, cancellationProvider)

private fun isJsonBlock(tokenList: TokenList, open: SyntaxElementType, cancellationProvider: CancellationProvider): Boolean {
  val checker = JsonBlockChecker(open, cancellationProvider)
  for (i in 0 until tokenList.tokenCount) {
    if (!checker.add(tokenList.getTokenType(i))) return false
  }
  return checker.isBlock
}

/**
 * Checks that a sequence of tokens is one object or one array with correctly nested braces and brackets.
 *
 * The sequence starts with [open] and ends with its closing token.
 * Give each token to [add] in the order of the text, then read [isBlock].
 */
class JsonBlockChecker(private val open: SyntaxElementType, private val cancellationProvider: CancellationProvider) {
  private val stack = ArrayList<SyntaxElementType>()
  private var tokenCount = 0
  private var isClosed = false
  private var isBroken = false

  /** True if the tokens so far are one complete block. */
  val isBlock: Boolean
    get() = isClosed && !isBroken

  /**
   * Adds the next token. A null [type] is a token that is no brace and no bracket.
   *
   * @return false if no continuation of the tokens can make one block
   */
  fun add(type: SyntaxElementType?): Boolean {
    if (isBroken) return false
    if (tokenCount++ % 100 == 0) cancellationProvider.checkCancelled()
    if (isClosed || tokenCount == 1 && type !== open) {
      isBroken = true
      return false
    }
    when (type) {
      JsonSyntaxElementTypes.L_CURLY, JsonSyntaxElementTypes.L_BRACKET -> stack.add(type)
      JsonSyntaxElementTypes.R_CURLY -> isBroken = stack.removeLastOrNull() !== JsonSyntaxElementTypes.L_CURLY
      JsonSyntaxElementTypes.R_BRACKET -> isBroken = stack.removeLastOrNull() !== JsonSyntaxElementTypes.L_BRACKET
    }
    isClosed = stack.isEmpty()
    return !isBroken
  }
}

private const val JSON_PARSING_MAX_RECURSION_DEPTH: Int = 1000

/**
 * Returns true if the lazy parse of a container at [depthLevel] keeps its content flat: raw tokens without items.
 * [depthLevel] is the count of the parents of the container node.
 */
fun isContainerTooDeep(depthLevel: Int): Boolean =
  depthLevel * 2 > JSON_PARSING_MAX_RECURSION_DEPTH // multiplying by 2 because parser recursion depth increases faster than the tree depth

fun parseObject(syntaxTreeBuilder: SyntaxTreeBuilder, depthLevel: Int): ProductionResult =
  parseContainer(syntaxTreeBuilder, depthLevel, JsonSyntaxElementTypes.OBJECT)

fun parseArray(syntaxTreeBuilder: SyntaxTreeBuilder, depthLevel: Int): ProductionResult =
  parseContainer(syntaxTreeBuilder, depthLevel, JsonSyntaxElementTypes.ARRAY)

/**
 * Checks that each `{` and `[` of [tokenList] closes with its own `}` or `]`, in the right order.
 * It also checks that no closing token is extra.
 * The first token can be [leadingOpen], the opening token of the container, when the range starts at the container start.
 * The lazy parse collapses an object or an array by a count of its braces.
 * So a text that is not balanced changes the extent of a container around it. A reparse of the items of a container needs the old text and the new text balanced.
 */
fun areBracketsBalanced(
  tokenList: TokenList,
  cancellationProvider: CancellationProvider,
  leadingOpen: SyntaxElementType? = null,
): Boolean {
  val open = ArrayDeque<SyntaxElementType>()
  val count = tokenList.tokenCount
  var start = 0
  if (leadingOpen != null && count > 0 && tokenList.getTokenType(0) == leadingOpen) start = 1
  for (i in start until count) {
    if ((i and 0xff) == 0) cancellationProvider.checkCancelled()
    when (val type = tokenList.getTokenType(i)) {
      JsonSyntaxElementTypes.L_CURLY, JsonSyntaxElementTypes.L_BRACKET -> open.addLast(type)
      JsonSyntaxElementTypes.R_CURLY -> if (open.removeLastOrNull() != JsonSyntaxElementTypes.L_CURLY) return false
      JsonSyntaxElementTypes.R_BRACKET -> if (open.removeLastOrNull() != JsonSyntaxElementTypes.L_BRACKET) return false
    }
  }
  return open.isEmpty()
}

/**
 * Parses the items of an object between two safe points, for a reparse of `IReparseableChildrenElementType`.
 * The text starts at an item or at the opening brace of the object.
 * The parse ends where the stop of the builder ends the text, see [SyntaxTreeBuilder.markSafePoint].
 * The rule is `object_content` of the grammar, so the items parse as in a full parse, the safe points included.
 * The root of the production has the type of the container, as the root of a parse of the whole container.
 */
fun parseObjectItems(syntaxTreeBuilder: SyntaxTreeBuilder, fromContainerStart: Boolean): ProductionResult =
  parseItems(syntaxTreeBuilder, JsonSyntaxElementTypes.OBJECT, JsonSyntaxElementTypes.L_CURLY, JsonSyntaxElementTypes.R_CURLY, fromContainerStart,
             JsonSyntaxParser::object_content)

/** Parses the items of an array between two safe points, see [parseObjectItems]. */
fun parseArrayItems(syntaxTreeBuilder: SyntaxTreeBuilder, fromContainerStart: Boolean): ProductionResult =
  parseItems(syntaxTreeBuilder, JsonSyntaxElementTypes.ARRAY, JsonSyntaxElementTypes.L_BRACKET, JsonSyntaxElementTypes.R_BRACKET, fromContainerStart,
             JsonSyntaxParser::array_content)

/**
 * [fromContainerStart] is true when the text starts with the opening token of the container.
 * Then the parse skips it, as the container rule does before the content rule.
 */
private fun parseItems(
  syntaxTreeBuilder: SyntaxTreeBuilder,
  rootType: SyntaxElementType,
  openingToken: SyntaxElementType,
  closingToken: SyntaxElementType,
  fromContainerStart: Boolean,
  contentRule: (SyntaxGeneratedParserRuntime, Int) -> Boolean,
): ProductionResult {
  val runtime = createRuntime(syntaxTreeBuilder)
  val marker = syntaxTreeBuilder.mark()
  if (fromContainerStart && syntaxTreeBuilder.tokenType == openingToken) {
    syntaxTreeBuilder.advanceLexer()
  }
  contentRule(runtime, CONTAINER_CONTENT_LEVEL)
  if (syntaxTreeBuilder.tokenType == closingToken) {
    syntaxTreeBuilder.advanceLexer()
  }
  // Without a stop of the builder the platform refuses the fragment, so leftover tokens only keep the production balanced.
  syntaxTreeBuilder.advanceToEOF()
  marker.done(rootType)
  return prepareProduction(syntaxTreeBuilder)
}

/** The rule level of the content of a container in a lazy parse of the container: `parse` is 0, `object` is 1. */
private const val CONTAINER_CONTENT_LEVEL = 2

private fun createRuntime(syntaxTreeBuilder: SyntaxTreeBuilder): SyntaxGeneratedParserRuntime {
  val runtime = SyntaxGeneratedParserRuntime(
    syntaxBuilder = syntaxTreeBuilder,
    maxRecursionDepth = JSON_PARSING_MAX_RECURSION_DEPTH,
    isLanguageCaseSensitive = true,
    braces = syntaxDefinition.getPairedBraces(),
    logger = logger("com.intellij.json.syntax.JsonSyntaxParser"),
    parserUserState = null
  )
  runtime.init(JsonSyntaxParser::parse, JsonSyntaxParser.EXTENDS_SETS_)
  return runtime
}

private fun parseContainer(syntaxTreeBuilder: SyntaxTreeBuilder, depthLevel: Int, elementType: SyntaxElementType): ProductionResult {
  if (isContainerTooDeep(depthLevel)) {
    val marker = syntaxTreeBuilder.mark()
    syntaxTreeBuilder.advanceToEOF()
    marker.done(elementType)
  }
  else {
    val runtime = SyntaxGeneratedParserRuntime(
      syntaxBuilder = syntaxTreeBuilder,
      maxRecursionDepth = JSON_PARSING_MAX_RECURSION_DEPTH,
      isLanguageCaseSensitive = true,
      braces = syntaxDefinition.getPairedBraces(),
      logger = logger("com.intellij.json.syntax.JsonSyntaxParser"),
      parserUserState = null
    )
    JsonSyntaxParser.parse(elementType, runtime)
  }
  return prepareProduction(syntaxTreeBuilder)
}
