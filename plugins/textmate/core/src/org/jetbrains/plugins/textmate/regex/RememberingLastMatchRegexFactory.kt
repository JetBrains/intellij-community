package org.jetbrains.plugins.textmate.regex

import kotlinx.coroutines.Runnable
import org.jetbrains.plugins.textmate.concurrent.TextMateThreadLocal
import org.jetbrains.plugins.textmate.createTextMateThreadLocal
import org.jetbrains.plugins.textmate.regex.MatchData.Companion.NOT_MATCHED

class RememberingLastMatchRegexFactory(private val delegate: RegexFactory) : RegexFactory {
  override fun regex(pattern: CharSequence): RegexFacade {
    val anchors = RegexAnchors.of(pattern)
    return TextMateRegexFacadeRememberLastMatch(delegate = delegate.regex(pattern),
                                                hasGMatch = anchors.hasBeginPositionAnchor,
                                                hasAMatch = anchors.hasBeginStringAnchor,
                                                hasKMatch = anchors.hasMatchStartReset)
  }

  override fun string(string: CharSequence): TextMateString {
    return delegate.string(string)
  }
}

private class TextMateRegexFacadeRememberLastMatch(private val delegate: RegexFacade,
                                                   private val hasGMatch: Boolean,
                                                   private val hasAMatch: Boolean,
                                                   private val hasKMatch: Boolean): RegexFacade {
  private val matchResult: TextMateThreadLocal<LastMatch?> = createTextMateThreadLocal()

  override fun match(string: TextMateString, checkCancelledCallback: Runnable?): MatchData {
    return delegate.match(string, checkCancelledCallback)
  }

  override fun match(string: TextMateString, byteOffset: TextMateByteOffset, matchBeginPosition: Boolean, matchBeginString: Boolean, checkCancelledCallback: Runnable?): MatchData {
    val lastResult = matchResult.get()
    val lastStringId = lastResult?.stringId
    val lastOffset = lastResult?.offset ?: Int.MAX_VALUE.byteOffset()
    val lastMatchBeginPosition = lastResult?.matchBeginPosition ?: true
    val lastMatchBeginString = lastResult?.matchBeginString ?: true
    val lastMatch = lastResult?.matchData ?: NOT_MATCHED

    if (lastStringId == string.id &&
        lastOffset <= byteOffset &&
        (!hasAMatch || (byteOffset == lastOffset && matchBeginString == lastMatchBeginString)) &&
        (!hasGMatch || (byteOffset == lastOffset && matchBeginPosition == lastMatchBeginPosition))) {
      if (!lastMatch.matched || lastMatch.byteRange().start >= byteOffset && (!hasKMatch || byteOffset == lastOffset)) {
        return lastMatch
      }
    }

    return delegate.match(string, byteOffset, matchBeginPosition, matchBeginString, checkCancelledCallback).also { matchData ->
      matchResult.set(LastMatch(string.id, byteOffset, matchBeginPosition, matchBeginString, matchData))
    }
  }

  override fun close() {
    delegate.close()
  }

  private class LastMatch(
    val stringId: Any?,
    val offset: TextMateByteOffset,
    val matchBeginPosition: Boolean,
    val matchBeginString: Boolean,
    val matchData: MatchData,
  )
}

/**
 * The constructs of a pattern that make a search result depend on the search start.
 * `\G` matches at the end of the previous match, and `\A` matches at the beginning of the string.
 * `\K` moves the start of a match after text that the match consumed, so a later search start can lose the match.
 * A later search start can not find a match that an earlier one did not find, also with `\K`.
 * A result of a search without these constructs stays valid for a later search start, up to the start of the match.
 */
internal class RegexAnchors private constructor(
  val hasBeginPositionAnchor: Boolean,
  val hasBeginStringAnchor: Boolean,
  val hasMatchStartReset: Boolean,
) {
  companion object {
    private val NONE = RegexAnchors(hasBeginPositionAnchor = false, hasBeginStringAnchor = false, hasMatchStartReset = false)

    fun of(pattern: CharSequence): RegexAnchors {
      var hasG = false
      var hasA = false
      var hasK = false
      var i = 0
      while (i < pattern.length - 1) {
        if (pattern[i] == '\\') {
          i += 1
          when (pattern[i]) {
            'G' -> hasG = true
            'A' -> hasA = true
            'K' -> hasK = true
          }
        }
        i += 1
      }
      return if (!hasG && !hasA && !hasK) NONE else RegexAnchors(hasG, hasA, hasK)
    }
  }
}
