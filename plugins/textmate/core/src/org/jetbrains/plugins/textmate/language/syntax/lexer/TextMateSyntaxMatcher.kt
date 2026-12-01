package org.jetbrains.plugins.textmate.language.syntax.lexer

import kotlinx.coroutines.Runnable
import org.jetbrains.plugins.textmate.Constants
import org.jetbrains.plugins.textmate.language.syntax.InjectionNodeDescriptor
import org.jetbrains.plugins.textmate.language.syntax.SyntaxNodeDescriptor
import org.jetbrains.plugins.textmate.language.syntax.SyntaxNodeDescriptorImpl
import org.jetbrains.plugins.textmate.language.syntax.selector.TextMateSelectorWeigher
import org.jetbrains.plugins.textmate.language.syntax.selector.TextMateWeigh
import org.jetbrains.plugins.textmate.regex.DefaultRegexProvider
import org.jetbrains.plugins.textmate.regex.MatchData
import org.jetbrains.plugins.textmate.regex.RegexFactory
import org.jetbrains.plugins.textmate.regex.RegexProvider
import org.jetbrains.plugins.textmate.regex.TextMateByteOffset
import org.jetbrains.plugins.textmate.regex.TextMateString
import org.jetbrains.plugins.textmate.regex.TextMateStringImpl

interface TextMateSyntaxMatcher {
  fun matchRule(
    syntaxNodeDescriptor: SyntaxNodeDescriptor,
    string: TextMateString,
    byteOffset: TextMateByteOffset,
    matchBeginPosition: Boolean,
    matchBeginString: Boolean,
    priority: TextMateWeigh.Priority,
    currentScope: TextMateScope,
    injections: List<InjectionNodeDescriptor>,
    checkCancelledCallback: Runnable?,
  ): TextMateLexerState

  fun matchStringRegex(
    keyName: Constants.StringKey,
    string: TextMateString,
    byteOffset: TextMateByteOffset,
    matchBeginPosition: Boolean,
    matchBeginString: Boolean,
    lexerState: TextMateLexerState,
    checkCancelledCallback: Runnable?,
  ): MatchData

  fun <T> matchingString(s: CharSequence, body: (TextMateString) -> T): T
}

class TextMateSyntaxMatcherImpl(
  private val regexProvider: RegexProvider,
  private val mySelectorWeigher: TextMateSelectorWeigher,
) : TextMateSyntaxMatcher {

  @Deprecated("Use TextMateSyntaxMatcherImpl(RegexFactory, TextMateSelectorWeigher)")
  constructor(regexFactory: RegexFactory,
              weigher: TextMateSelectorWeigher) : this(DefaultRegexProvider(regexFactory), weigher)

  override fun matchRule(
    syntaxNodeDescriptor: SyntaxNodeDescriptor,
    string: TextMateString,
    byteOffset: TextMateByteOffset,
    matchBeginPosition: Boolean,
    matchBeginString: Boolean,
    priority: TextMateWeigh.Priority,
    currentScope: TextMateScope,
    injections: List<InjectionNodeDescriptor>,
    checkCancelledCallback: Runnable?,
  ): TextMateLexerState {
    val compiledRule = compiledRule(syntaxNodeDescriptor)
    val searchCache = compiledRule.searchCache(string.id)
    val flags = (if (matchBeginPosition) TextMateCompiledRule.FLAG_MATCH_BEGIN_POSITION else 0) or
                (if (matchBeginString) TextMateCompiledRule.FLAG_MATCH_BEGIN_STRING else 0)
    val best = matchEntries(entries = compiledRule.entries,
                            searchCache = searchCache,
                            string = string,
                            byteOffset = byteOffset,
                            flags = flags,
                            priority = priority,
                            currentScope = currentScope)
    val resultState = if (best == null) {
      TextMateLexerState.notMatched(syntaxNodeDescriptor)
    }
    else if (best is TextMateCompiledRule.Leaf) {
      TextMateLexerState(best.node, searchCache.results[best.slot]!!, priority, byteOffset, string)
    }
    else {
      best as TextMateLexerState
    }
    return moreImportantState(resultState, matchInjections(syntaxNodeDescriptor = syntaxNodeDescriptor,
                                                           string = string,
                                                           byteOffset = byteOffset,
                                                           matchBeginPosition = matchBeginPosition,
                                                           matchBeginString = matchBeginString,
                                                           currentScope = currentScope,
                                                           injections = injections,
                                                           checkCancelledCallback = checkCancelledCallback))
  }

  override fun matchStringRegex(
    keyName: Constants.StringKey,
    string: TextMateString,
    byteOffset: TextMateByteOffset,
    matchBeginPosition: Boolean,
    matchBeginString: Boolean,
    lexerState: TextMateLexerState,
    checkCancelledCallback: Runnable?,
  ): MatchData {
    val regex = lexerState.syntaxRule.getStringAttribute(keyName)
    if (regex.isNullOrEmpty()) return MatchData.NOT_MATCHED
    val regexString = if (lexerState.syntaxRule.hasBackReference(keyName)) {
      SyntaxMatchUtils.replaceGroupsWithMatchDataInRegex(regex, lexerState.capturedTexts)
    }
    else {
      regex
    }
    return regexProvider.withRegex(regexString) { regexFacade ->
      regexFacade.match(string = string,
                        byteOffset = byteOffset,
                        matchBeginPosition = matchBeginPosition,
                        matchBeginString = matchBeginString,
                        checkCancelledCallback = checkCancelledCallback)
    }
  }

  override fun <T> matchingString(s: CharSequence, body: (TextMateString) -> T): T {
    return regexProvider.withString(s, body)
  }

  private fun compiledRule(syntaxNodeDescriptor: SyntaxNodeDescriptor): TextMateCompiledRule {
    if (syntaxNodeDescriptor !is SyntaxNodeDescriptorImpl) {
      return TextMateCompiledRule.compile(syntaxNodeDescriptor)
    }
    return syntaxNodeDescriptor.compiledRule ?: TextMateCompiledRule.compile(syntaxNodeDescriptor).also {
      syntaxNodeDescriptor.compiledRule = it
    }
  }

  /**
   * Finds the most important match among [entries], as [moreImportantState] would choose it.
   * All candidates have the same priority, so the earlier entry wins a tie.
   *
   * Returns null when nothing matches, a [TextMateCompiledRule.Leaf] whose result is in [searchCache],
   * or the state that a [TextMateCompiledRule.Nested] entry matched.
   * Only the result becomes a [TextMateLexerState], so a step allocates no state for a losing child.
   */
  private fun matchEntries(
    entries: Array<Any>,
    searchCache: TextMateCompiledRule.SearchCache,
    string: TextMateString,
    byteOffset: TextMateByteOffset,
    flags: Int,
    priority: TextMateWeigh.Priority,
    currentScope: TextMateScope,
  ): Any? {
    var best: Any? = null
    var bestMatch: MatchData = MatchData.NOT_MATCHED
    for (entry in entries) {
      val candidate: Any?
      val candidateMatch: MatchData
      if (entry is TextMateCompiledRule.Leaf) {
        candidate = entry
        candidateMatch = matchLeaf(entry, searchCache, string, byteOffset, flags)
      }
      else if (entry is TextMateCompiledRule.Group) {
        candidate = matchEntries(entry.entries, searchCache, string, byteOffset, flags, priority, currentScope)
        candidateMatch = candidateMatchData(candidate, searchCache)
      }
      else {
        // container nodes only group their children; injections are matched once per scan
        // at the top level, not on every nesting level
        val state = matchRule(syntaxNodeDescriptor = (entry as TextMateCompiledRule.Nested).node,
                              string = string,
                              byteOffset = byteOffset,
                              matchBeginPosition = flags and TextMateCompiledRule.FLAG_MATCH_BEGIN_POSITION != 0,
                              matchBeginString = flags and TextMateCompiledRule.FLAG_MATCH_BEGIN_STRING != 0,
                              priority = priority,
                              currentScope = currentScope,
                              injections = emptyList(),
                              checkCancelledCallback = null)
        candidate = state
        candidateMatch = state.matchData
      }
      if (candidateMatch.matched &&
          (!bestMatch.matched ||
           candidateMatch.startByteOffset() < bestMatch.startByteOffset() &&
           (!candidateMatch.isEmptyMatch() || bestMatch.isEmptyMatch() || candidateHasBegin(candidate)))) {
        best = candidate
        bestMatch = candidateMatch
      }
      if (bestMatch.matched && bestMatch.startByteOffset() == byteOffset.offset) {
        // Optimization. There cannot be anything more `important` than the current state matched from the very beginning
        break
      }
    }
    return best
  }

  private fun candidateMatchData(candidate: Any?, searchCache: TextMateCompiledRule.SearchCache): MatchData {
    return if (candidate == null) {
      MatchData.NOT_MATCHED
    }
    else if (candidate is TextMateCompiledRule.Leaf) {
      searchCache.results[candidate.slot]!!
    }
    else {
      (candidate as TextMateLexerState).matchData
    }
  }

  private fun candidateHasBegin(candidate: Any?): Boolean {
    return if (candidate is TextMateCompiledRule.Leaf) candidate.hasBegin else hasBeginKey(candidate as TextMateLexerState)
  }

  /**
   * Matches the pattern of [leaf], or gives back the result of an earlier search on the same string.
   * The reuse rules are the rules of [org.jetbrains.plugins.textmate.regex.RememberingLastMatchRegexFactory].
   * A search from an earlier start that found no match, or a match at or after [byteOffset], gives the same result.
   * A `\G` or `\A` pattern reuses a result only for the same start and the same anchor flags.
   * A `\K` pattern reuses a match only for the same start. Its result with no match stays valid for a later start.
   */
  private fun matchLeaf(
    leaf: TextMateCompiledRule.Leaf,
    searchCache: TextMateCompiledRule.SearchCache,
    string: TextMateString,
    byteOffset: TextMateByteOffset,
    flags: Int,
  ): MatchData {
    val slot = leaf.slot
    val searchStart = searchCache.searchStarts[slot]
    if (searchStart >= 0 && searchStart <= byteOffset.offset) {
      val searchFlags = searchCache.searchFlags[slot].toInt()
      val sameStart = searchStart == byteOffset.offset
      if ((!leaf.hasBeginStringAnchor ||
           sameStart && (searchFlags and TextMateCompiledRule.FLAG_MATCH_BEGIN_STRING) == (flags and TextMateCompiledRule.FLAG_MATCH_BEGIN_STRING)) &&
          (!leaf.hasBeginPositionAnchor ||
           sameStart && (searchFlags and TextMateCompiledRule.FLAG_MATCH_BEGIN_POSITION) == (flags and TextMateCompiledRule.FLAG_MATCH_BEGIN_POSITION))) {
        val lastMatch = searchCache.results[slot]!!
        if (!lastMatch.matched || lastMatch.startByteOffset() >= byteOffset.offset && (!leaf.hasMatchStartReset || sameStart)) {
          return lastMatch
        }
      }
    }
    val matchData = searchLeaf(leaf, string, byteOffset, flags)
    searchCache.searchStarts[slot] = byteOffset.offset
    searchCache.searchFlags[slot] = flags.toByte()
    searchCache.results[slot] = matchData
    return matchData
  }

  private fun searchLeaf(leaf: TextMateCompiledRule.Leaf, string: TextMateString, byteOffset: TextMateByteOffset, flags: Int): MatchData {
    if (string is TextMateStringImpl) {
      val firstBytes = leaf.firstBytes
      if (firstBytes != null && !firstBytes.intersects(string.byteSet())) {
        // the line holds no byte that can start a match
        return MatchData.NOT_MATCHED
      }
      val literals = leaf.literals
      if (literals != null && (!literals.wordBoundaries || string.isAllAscii())) {
        return literals.search(string.bytes, byteOffset.offset)
      }
    }
    return regexProvider.withRegex(leaf.pattern) { regex ->
      regex.match(string = string,
                  byteOffset = byteOffset,
                  matchBeginPosition = flags and TextMateCompiledRule.FLAG_MATCH_BEGIN_POSITION != 0,
                  matchBeginString = flags and TextMateCompiledRule.FLAG_MATCH_BEGIN_STRING != 0,
                  checkCancelledCallback = null)
    }
  }

  private fun hasBeginKey(lexerState: TextMateLexerState): Boolean {
    return lexerState.syntaxRule.getStringAttribute(Constants.StringKey.BEGIN) != null
  }

  private fun moreImportantState(oldState: TextMateLexerState, newState: TextMateLexerState): TextMateLexerState {
    if (!newState.matchData.matched) {
      return oldState
    }
    else if (!oldState.matchData.matched) {
      return newState
    }
    val newScore = newState.matchData.byteRange().start
    val oldScore = oldState.matchData.byteRange().start
    if (newScore < oldScore || newScore == oldScore && newState.priorityMatch > oldState.priorityMatch) {
      if (!newState.matchData.byteRange().isEmpty || oldState.matchData.byteRange().isEmpty || hasBeginKey(newState)) {
        return newState
      }
    }
    return oldState
  }

  private fun matchInjections(
    syntaxNodeDescriptor: SyntaxNodeDescriptor,
    string: TextMateString,
    byteOffset: TextMateByteOffset,
    matchBeginPosition: Boolean,
    matchBeginString: Boolean,
    currentScope: TextMateScope,
    injections: List<InjectionNodeDescriptor>,
    checkCancelledCallback: Runnable?,
  ): TextMateLexerState {
    var resultState = TextMateLexerState.notMatched(syntaxNodeDescriptor)

    for (injection in injections) {
      val selectorWeigh = mySelectorWeigher.weigh(injection.selector, currentScope)
      if (selectorWeigh.weigh <= 0) {
        continue
      }
      val injectionState =
        matchRule(
          syntaxNodeDescriptor = injection.syntaxNodeDescriptor,
          string = string,
          byteOffset = byteOffset,
          matchBeginPosition = matchBeginPosition,
          matchBeginString = matchBeginString,
          priority = selectorWeigh.priority,
          currentScope = currentScope,
          injections = emptyList(),
          checkCancelledCallback = checkCancelledCallback
        )

      resultState = moreImportantState(resultState, injectionState)
    }

    return resultState
  }
}
