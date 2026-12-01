package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.Constants
import org.jetbrains.plugins.textmate.concurrent.TextMateThreadLocal
import org.jetbrains.plugins.textmate.createTextMateThreadLocal
import org.jetbrains.plugins.textmate.language.syntax.SyntaxNodeDescriptor
import org.jetbrains.plugins.textmate.regex.MatchData
import org.jetbrains.plugins.textmate.regex.LiteralAlternation
import org.jetbrains.plugins.textmate.regex.RegexAnchors
import org.jetbrains.plugins.textmate.regex.RegexFirstBytes
import org.jetbrains.plugins.textmate.regex.TextMateByteSet

/**
 * The child rules of one syntax node, in the form that [TextMateSyntaxMatcherImpl.matchRule] walks at each lexer step.
 *
 * The compiled rule reads the grammar once, so a lexer step reads no rule attribute.
 * The entries keep the order and the nesting of the child rules.
 * A child that only groups other rules becomes a [Group] of its own children, and a child that can never match is left out.
 *
 * The compiled rule holds no regex. The matcher gets the regex of a [Leaf] from its regex provider,
 * and only when [SearchCache] has no reusable result for the leaf.
 */
internal class TextMateCompiledRule private constructor(
  /** [Leaf], [Group] and [Nested] entries, in the order of the child rules. */
  val entries: Array<Any>,
  /** The count of distinct patterns of the leaves. A leaf with the same pattern as another leaf shares its slot. */
  val slotCount: Int,
) {
  /**
   * A child with a `match` or a `begin` pattern.
   * A rule with both keys matches its `match` pattern. [hasBegin] is still true for it, because the choice of the match reads the `begin` key.
   */
  class Leaf(
    val node: SyntaxNodeDescriptor,
    val pattern: CharSequence,
    val slot: Int,
    val hasBegin: Boolean,
    val hasBeginPositionAnchor: Boolean,
    val hasBeginStringAnchor: Boolean,
    val hasMatchStartReset: Boolean,
    /** The bytes that can start a match, see [RegexFirstBytes]. Null when any byte can start a match. */
    val firstBytes: TextMateByteSet?,
    /** The pattern as literals, searched without the regex provider. Null when the pattern has another form. */
    val literals: LiteralAlternation?,
  )

  /** A child that only groups other rules. Its entries are matched like the entries of the compiled rule. */
  class Group(val entries: Array<Any>)

  /**
   * A grouping child that is not inlined, because it includes itself or the inlined form grows too large.
   * The matcher matches it with a recursive [TextMateSyntaxMatcherImpl.matchRule] call.
   */
  class Nested(val node: SyntaxNodeDescriptor)

  /**
   * The last search result of each slot on one line.
   * The thread that lexes the line owns the cache, so it needs no lock.
   * A search start of -1 marks a slot with no search on the line.
   */
  class SearchCache(slotCount: Int) {
    var stringId: Any? = null
    val searchStarts: IntArray = IntArray(slotCount)
    /** The anchor flags of the last search, see [FLAG_MATCH_BEGIN_POSITION] and [FLAG_MATCH_BEGIN_STRING]. */
    val searchFlags: ByteArray = ByteArray(slotCount)
    val results: Array<MatchData?> = arrayOfNulls(slotCount)

    fun reset(newStringId: Any) {
      stringId = newStringId
      searchStarts.fill(-1)
      results.fill(null)
    }
  }

  private val searchCache: TextMateThreadLocal<SearchCache?> = createTextMateThreadLocal()

  /** Gives the search cache of the current thread for the string with [stringId]. */
  fun searchCache(stringId: Any): SearchCache {
    var cache = searchCache.get()
    if (cache == null) {
      cache = SearchCache(slotCount)
      searchCache.set(cache)
    }
    if (cache.stringId !== stringId) {
      cache.reset(stringId)
    }
    return cache
  }

  companion object {
    const val FLAG_MATCH_BEGIN_POSITION: Int = 1
    const val FLAG_MATCH_BEGIN_STRING: Int = 2

    /**
     * The maximal count of child rules that the inlined grouping children of one rule can add.
     * A grammar that includes one large group from many places would otherwise copy that group many times.
     * A group that does not fit stays [Nested].
     */
    private const val MAX_INLINED_ENTRIES = 1024

    /** The maximal nesting of inlined grouping children. A grammar can include a group from itself through a proxy node. */
    private const val MAX_INLINED_DEPTH = 16

    fun compile(node: SyntaxNodeDescriptor): TextMateCompiledRule {
      // the leaves with an equal pattern share the slot and the pattern analysis
      val patterns = HashMap<String, Leaf>()
      // the patterns in the order of their slots, to drop the patterns of a group that is not inlined
      val slotPatterns = ArrayList<String>()
      var inlinedEntries = 0
      val path = ArrayList<SyntaxNodeDescriptor>()

      fun leaf(child: SyntaxNodeDescriptor, pattern: CharSequence, hasBegin: Boolean): Leaf {
        val patternString = pattern.toString()
        val same = patterns[patternString]
        if (same != null) {
          return Leaf(node = child,
                      pattern = same.pattern,
                      slot = same.slot,
                      hasBegin = hasBegin,
                      hasBeginPositionAnchor = same.hasBeginPositionAnchor,
                      hasBeginStringAnchor = same.hasBeginStringAnchor,
                      hasMatchStartReset = same.hasMatchStartReset,
                      firstBytes = same.firstBytes,
                      literals = same.literals)
        }
        val anchors = RegexAnchors.of(pattern)
        return Leaf(node = child,
                    pattern = pattern,
                    slot = patterns.size,
                    hasBegin = hasBegin,
                    hasBeginPositionAnchor = anchors.hasBeginPositionAnchor,
                    hasBeginStringAnchor = anchors.hasBeginStringAnchor,
                    hasMatchStartReset = anchors.hasMatchStartReset,
                    firstBytes = RegexFirstBytes.of(pattern),
                    literals = LiteralAlternation.of(pattern)).also {
          patterns[patternString] = it
          slotPatterns.add(patternString)
        }
      }

      /** Returns null when an inlined group exceeds the budget of [MAX_INLINED_ENTRIES]. */
      fun compileChildren(parent: SyntaxNodeDescriptor, inlined: Boolean): Array<Any>? {
        val entries = ArrayList<Any>()
        for (child in parent.children) {
          if (inlined && ++inlinedEntries > MAX_INLINED_ENTRIES) {
            return null
          }
          val match = child.getStringAttribute(Constants.StringKey.MATCH)
          val begin = child.getStringAttribute(Constants.StringKey.BEGIN)
          if (match != null) {
            if (match.isNotEmpty()) {
              entries.add(leaf(child, match, hasBegin = begin != null))
            }
          }
          else if (begin != null) {
            if (begin.isNotEmpty()) {
              entries.add(leaf(child, begin, hasBegin = true))
            }
          }
          else if (child.getStringAttribute(Constants.StringKey.END) == null) {
            val groupEntries = if (path.size > MAX_INLINED_DEPTH || path.any { it === child }) {
              null
            }
            else {
              val slotCount = slotPatterns.size
              path.add(child)
              compileChildren(child, inlined = true).also {
                path.removeAt(path.size - 1)
                if (it == null) {
                  // a slot of a dropped leaf would only take memory in each search cache
                  while (slotPatterns.size > slotCount) {
                    patterns.remove(slotPatterns.removeAt(slotPatterns.size - 1))
                  }
                }
              }
            }
            when {
              groupEntries == null -> entries.add(Nested(child))
              groupEntries.isNotEmpty() -> entries.add(Group(groupEntries))
            }
          }
        }
        return entries.toTypedArray()
      }

      path.add(node)
      val entries = compileChildren(node, inlined = false)!!
      return TextMateCompiledRule(entries, patterns.size)
    }
  }
}
