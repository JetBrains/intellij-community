// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json

import com.intellij.json.psi.impl.JsonLazyArrayImpl
import com.intellij.json.psi.impl.JsonLazyObjectImpl
import com.intellij.json.syntax.JsonBlockChecker
import com.intellij.json.syntax.JsonLazyParsing
import com.intellij.json.syntax.JsonSyntaxElementTypes
import com.intellij.json.syntax.JsonSyntaxLexer
import com.intellij.json.syntax.areBracketsBalanced
import com.intellij.json.syntax.isArrayReparseable
import com.intellij.json.syntax.isContainerTooDeep
import com.intellij.json.syntax.isObjectReparseable
import com.intellij.json.syntax.parseArray
import com.intellij.json.syntax.parseArrayItems
import com.intellij.json.syntax.parseObject
import com.intellij.json.syntax.parseObjectItems
import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.syntax.CancellationProvider
import com.intellij.platform.syntax.Logger
import com.intellij.platform.syntax.SyntaxElementType
import com.intellij.platform.syntax.lexer.Lexer
import com.intellij.platform.syntax.lexer.TokenList
import com.intellij.platform.syntax.lexer.performLexing
import com.intellij.platform.syntax.parser.ProductionResult
import com.intellij.platform.syntax.parser.SyntaxTreeBuilder
import com.intellij.platform.syntax.psi.LanguageSyntaxDefinitions
import com.intellij.platform.syntax.psi.PsiSyntaxBuilderFactory
import com.intellij.platform.syntax.psi.asSyntaxLogger
import com.intellij.platform.syntax.psi.registerParse
import com.intellij.json.psi.JsonValue
import com.intellij.psi.PsiElement
import com.intellij.psi.TokenType
import com.intellij.psi.impl.source.DummyHolder
import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IReparseableChildrenElementType
import com.intellij.psi.tree.IReparseableElementType
import com.intellij.psi.tree.TokenSet

object JsonElementFactory {
  @JvmStatic
  fun getType(name: String): IElementType = when (name) {
    "OBJECT" -> if (JsonLazyParsing) LAZY_OBJECT else OBJECT
    "ARRAY" -> if (JsonLazyParsing) LAZY_ARRAY else ARRAY
    else -> throw IllegalArgumentException(name)
  }

  /** Returns the token type of [name]. A string, number, identifier or comment token can get a new text without a reparse of the file. */
  @JvmStatic
  fun getTokenType(name: String): IElementType = when (name) {
    "DOUBLE_QUOTED_STRING" -> JsonReparseableTokenType(name, JsonSyntaxElementTypes.DOUBLE_QUOTED_STRING)
    "SINGLE_QUOTED_STRING" -> JsonReparseableTokenType(name, JsonSyntaxElementTypes.SINGLE_QUOTED_STRING)
    "NUMBER" -> JsonReparseableTokenType(name, JsonSyntaxElementTypes.NUMBER)
    "IDENTIFIER" -> JsonReparseableTokenType(name, JsonSyntaxElementTypes.IDENTIFIER)
    "LINE_COMMENT" -> JsonReparseableTokenType(name, JsonSyntaxElementTypes.LINE_COMMENT)
    "BLOCK_COMMENT" -> JsonReparseableTokenType(name, JsonSyntaxElementTypes.BLOCK_COMMENT)
    else -> JsonTokenType(name)
  }

  private val LAZY_OBJECT: IElementType = JsonLazyContainerElementType(
    name = "OBJECT",
    createNode = { JsonLazyObjectImpl(it) },
    open = JsonSyntaxElementTypes.L_CURLY,
    isReparseable = { tokenList, cancellationProvider -> isObjectReparseable(tokenList, cancellationProvider) },
    parseContents = { builder, deepLevel -> parseObject(builder, deepLevel) },
    parseItems = { builder, fromContainerStart -> parseObjectItems(builder, fromContainerStart) },
    isItemSafePoint = { child -> child.elementType == JsonElementTypes.PROPERTY && isAfterOpeningOrComma(child, JsonElementTypes.L_CURLY) },
    isClosingToken = { child -> child.elementType == JsonElementTypes.R_CURLY },
  )

  private val LAZY_ARRAY: IElementType = JsonLazyContainerElementType(
    name = "ARRAY",
    createNode = { JsonLazyArrayImpl(it) },
    open = JsonSyntaxElementTypes.L_BRACKET,
    isReparseable = { tokenList, cancellationProvider -> isArrayReparseable(tokenList, cancellationProvider) },
    parseContents = { builder, deepLevel -> parseArray(builder, deepLevel) },
    parseItems = { builder, fromContainerStart -> parseArrayItems(builder, fromContainerStart) },
    isItemSafePoint = { child -> child.elementType in VALUE_TYPES && isAfterOpeningOrComma(child, JsonElementTypes.L_BRACKET) },
    isClosingToken = { child -> child.elementType == JsonElementTypes.R_BRACKET },
  )

  private val OBJECT: IElementType = JsonElementType("OBJECT")
  private val ARRAY: IElementType = JsonElementType("ARRAY")

  /** The types of the nodes whose PSI is a [JsonValue]. Lazy, because [JsonElementTypes] creates the types of this object. */
  private val VALUE_TYPES: TokenSet by lazy {
    TokenSet.create(JsonElementTypes.OBJECT, JsonElementTypes.ARRAY, JsonElementTypes.STRING_LITERAL, JsonElementTypes.NUMBER_LITERAL,
                    JsonElementTypes.BOOLEAN_LITERAL, JsonElementTypes.NULL_LITERAL, JsonElementTypes.REFERENCE_EXPRESSION, JsonElementTypes.VALUE)
  }

  /**
   * Returns true if the item [child] follows the opening token [opening] of its container or a comma, and no error element is before it.
   * The parser declares a safe point at an item of the item loop only. After an error, the loop can be in a recovery.
   * Or the loop has ended, and the values after it are leftovers. A comma separates the leftovers as in the item loop.
   * A property after a recovery is also unsafe for another reason.
   * The next change of the item before it can take that property into the item, for example `"k": "b": 2` after `"k": 1`.
   * The rule says no for every item after an error, also for an item after a doubled comma.
   * So a range in a broken container runs further.
   */
  private fun isAfterOpeningOrComma(child: ASTNode, opening: IElementType): Boolean {
    val type = TreeUtil.skipWhitespaceAndComments(child.treePrev, false)?.elementType
    return (type == opening || type == JsonElementTypes.COMMA) && !hasErrorBefore(child)
  }

  /**
   * Returns true if an error element is among the siblings before [child].
   * The walk checks the element types only, so it makes no PSI.
   * An empty error element at the offset of [child] is before it, because [child] has a text.
   */
  private fun hasErrorBefore(child: ASTNode): Boolean {
    var sibling = child.treePrev
    while (sibling != null) {
      if (sibling.elementType == TokenType.ERROR_ELEMENT) return true
      sibling = sibling.treePrev
    }
    return false
  }

  /**
   * A lazy container type with two reparse layers: the whole node, see [IReparseableElementType], and
   * a range of items between two safe points, see [IReparseableChildrenElementType].
   * The parser declares a safe point before each item and at the closing token, see `object_content` in `json.bnf`.
   * [isItemSafePoint] tells the same for an old child. A leftover value is no safe point.
   * [parseItems] parses the text of a range with the content rule of the container, so the items parse as in a full parse.
   * The registry key `json.reparse.children` turns the range reparse off.
   */
  private class JsonLazyContainerElementType(
    name: String,
    private val createNode: (CharSequence?) -> ASTNode,
    private val open: SyntaxElementType,
    private val isReparseable: (TokenList, CancellationProvider) -> Boolean,
    private val parseContents: (SyntaxTreeBuilder, Int) -> ProductionResult,
    private val parseItems: (SyntaxTreeBuilder, Boolean) -> ProductionResult,
    private val isItemSafePoint: (ASTNode) -> Boolean,
    /** A lambda, because the token types of [JsonElementTypes] are not ready while that class creates this type. */
    private val isClosingToken: (ASTNode) -> Boolean,
  ) : IReparseableElementType(name, JsonLanguage.INSTANCE), IReparseableChildrenElementType {
    override fun createNode(text: CharSequence?): ASTNode = createNode.invoke(text)

    /**
     * A container whose last child is not its closing token has no safe point.
     */
    override fun isSafePoint(container: ASTNode, child: ASTNode): Boolean {
      val last = container.lastChildNode ?: return false
      if (!isClosingToken(last)) return false
      return child === last || isItemSafePoint(child)
    }

    override fun reparseChildren(
      container: ASTNode,
      first: ASTNode,
      newText: CharSequence,
      reparse: IReparseableChildrenElementType.ChildrenReparse,
    ): ASTNode? {
      if (!Registry.`is`("json.reparse.children")) return null
      // The content of a too deep container is flat, see doParseContents, while the content rule gives items.
      if (isContainerTooDeep(depthOf(container))) return null
      val language = getLanguageForParser(container.psi)
      val lexer = findLexer(language)
      // The range starts at the opening token of the container when no safe point is before the change.
      val fromContainerStart = first == container.firstChildNode
      val syntaxBuilder = PsiSyntaxBuilderFactory.getInstance().createChildrenReparseBuilder(container, lexer, language, newText, reparse)
      val builder = syntaxBuilder.getSyntaxTreeBuilder()
      val fragment = registerParse(builder, language) {
        parseItems.invoke(builder, fromContainerStart)
        syntaxBuilder.getTreeBuilt()
      }
      val cut = reparse.cutChild ?: return null
      // The lazy parse collapses a container by a count of its braces, so an unbalanced range changes the extent of a container around it.
      val cancellationProvider = CancellationProvider { ProgressManager.checkCanceled() }
      val logger = thisLogger().asSyntaxLogger()
      val leadingOpen = if (fromContainerStart) open else null
      val oldText = textOf(first, cut.treePrev)
      // A deletion of whole items gives an empty fragment. It has no token, so its brackets are balanced.
      val isFragmentBalanced = fragment.textLength == 0 ||
                               areBracketsBalanced(tokensBefore(builder.tokens, fragment.textLength), cancellationProvider, leadingOpen)
      if (!isFragmentBalanced ||
          !areBracketsBalanced(performLexing(oldText, lexer, cancellationProvider, logger), cancellationProvider, leadingOpen)) {
        return null
      }
      return fragment
    }

    /**
     * Returns the tokens of [tokens] that start before [end].
     * The builder lexes the whole new text, and that text ends after the stop, at the end of the cut child.
     * The stop is at the start of a token, so these tokens are the tokens of the fragment.
     */
    private fun tokensBefore(tokens: TokenList, end: Int): TokenList {
      var low = 0
      var high = tokens.tokenCount
      while (low < high) {
        val mid = (low + high) ushr 1
        if (tokens.getTokenStart(mid) < end) low = mid + 1 else high = mid
      }
      return tokens.slice(0, low)
    }

    /** Checks the new text and the old text of [currentNode]. */
    override fun isReparseable(currentNode: ASTNode, newText: CharSequence, fileLanguage: Language, project: Project): Boolean {
      val lexer = findLexer(jsonDialectOf(currentNode.psi, fileLanguage))
      val cancellationProvider = CancellationProvider { ProgressManager.checkCanceled() }
      val logger = thisLogger().asSyntaxLogger()
      return isReparseable.invoke(performLexing(newText, lexer, cancellationProvider, logger), cancellationProvider) &&
             isOldTextBlock(currentNode, JsonBlockChecker(open, cancellationProvider), lexer, cancellationProvider, logger)
    }

    override fun getLanguageForParser(psi: PsiElement): Language = jsonDialectOf(psi, JsonLanguage.INSTANCE)

    override fun doParseContents(chameleon: ASTNode, psi: PsiElement): ASTNode? {
      val language = getLanguageForParser(psi)
      val lexer = findLexer(language)
      val syntaxBuilder = PsiSyntaxBuilderFactory.getInstance().createBuilder(chameleon, lexer, language, chameleon.getChars())
      val builder = syntaxBuilder.getSyntaxTreeBuilder()
      val deepLevel = depthOf(chameleon)
      return registerParse(builder, language) {
        parseContents.invoke(builder, deepLevel)
        syntaxBuilder.getTreeBuilt().getFirstChildNode()
      }
    }
  }

  /**
   * Returns the count of the parents of [node], as in the tree of a full parse.
   * A reparse puts a new node into a dummy holder whose context is the old node.
   * There, the walk counts the parents of the old node instead of the file element of the holder.
   * So the walk takes the context of a dummy holder as the node that the new node replaces, as in the holders of `BlockSupportImpl`.
   * Another holder can have another context. For example, the context of a copy from `ChangeUtil.copyElement` is the parent of the original.
   * In such a holder, the depth is approximate.
   */
  private fun depthOf(node: ASTNode): Int {
    var depth = 0
    var parent = node.treeParent
    while (parent != null) {
      if (parent.treeParent == null) {
        val context = (parent.psi as? DummyHolder)?.context?.node
        if (context != null) return depth + depthOf(context)
      }
      depth++
      parent = parent.treeParent
    }
    return depth
  }

  /** The text of the siblings [first] to [last], without the text of their parent. */
  private fun textOf(first: ASTNode, last: ASTNode): CharSequence {
    val text = StringBuilder()
    var child: ASTNode? = first
    while (child != null) {
      text.append(child.chars)
      if (child == last) break
      child = child.treeNext
    }
    return text
  }

  /**
   * Gives the tokens of the old text of [root] to [checker], and returns [JsonBlockChecker.isBlock].
   *
   * A parsed node gives its leaves. An unparsed node gives the tokens of its cached text, so the walk copies no text.
   */
  private fun isOldTextBlock(
    root: ASTNode,
    checker: JsonBlockChecker,
    lexer: Lexer,
    cancellationProvider: CancellationProvider,
    logger: Logger,
  ): Boolean {
    var node = root
    while (true) {
      if (node is LazyParseableElement && !node.isParsed) {
        val tokens = performLexing(node.chars, lexer, cancellationProvider, logger)
        for (i in 0 until tokens.tokenCount) {
          if (!checker.add(tokens.getTokenType(i))) return false
        }
      }
      else if (node !is CompositeElement) {
        if (!checker.add(braceOf(node))) return false
      }
      else {
        val firstChild = node.firstChildNode
        if (firstChild != null) {
          node = firstChild
          continue
        }
      }
      while (node !== root && node.treeNext == null) {
        node = node.treeParent
      }
      if (node === root) return checker.isBlock
      node = node.treeNext
    }
  }

  private fun braceOf(leaf: ASTNode): SyntaxElementType? = when (leaf.elementType) {
    JsonElementTypes.L_CURLY -> JsonSyntaxElementTypes.L_CURLY
    JsonElementTypes.R_CURLY -> JsonSyntaxElementTypes.R_CURLY
    JsonElementTypes.L_BRACKET -> JsonSyntaxElementTypes.L_BRACKET
    JsonElementTypes.R_BRACKET -> JsonSyntaxElementTypes.R_BRACKET
    else -> null
  }

  /**
   * Returns the JSON dialect to lex and to parse with.
   *
   * A host language embeds a JSON fragment. The fragment then reports the language of the host file.
   * That language is no JSON dialect, so use plain JSON for it.
   *
   * @param psi the element to take the dialect from, or null if the tree has no PSI yet
   * @param fallback the language to use if [psi] is null
   */
  private fun jsonDialectOf(psi: PsiElement?, fallback: Language): Language =
    if (psi != null) JsonDialectUtil.getLanguageOrDefaultJson(psi)
    else fallback as? JsonLanguage ?: JsonLanguage.INSTANCE

  /** Returns the lexer of [fileLanguage], or a plain JSON lexer with an error log if the language has no syntax definition. */
  internal fun findLexer(fileLanguage: Language): Lexer {
    val definition = LanguageSyntaxDefinitions.INSTANCE.forLanguage(fileLanguage) ?: run {
      thisLogger().error("No syntax definition found for language $fileLanguage")
      return JsonSyntaxLexer()
    }

    return definition.createLexer()
  }
}
