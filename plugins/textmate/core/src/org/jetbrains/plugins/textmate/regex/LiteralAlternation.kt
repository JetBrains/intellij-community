package org.jetbrains.plugins.textmate.regex

/**
 * A pattern that is an ordered alternation of ASCII literals, searched without a regex engine.
 *
 * Two forms are known:
 * - `(a|b|c)` or `(?:a|b|c)`: the literals hold any printable ASCII characters, with a backslash before a punctuation character.
 * - `\b(a|b|c)\b` or `\b(?:a|b|c)\b`: the literals hold only the word characters `[A-Za-z0-9_]`.
 *
 * The search gives the result of an Oniguruma search. Oniguruma tries the start offsets from left to right,
 * and at each offset it tries the literals in their order. The first literal that matches wins, also when a later one is longer.
 * With `\b` around word literals, only a whole word can match, so the word that starts at the offset must be one of the literals.
 * The search reads `\b` only on an ASCII string. A non-ASCII letter is a word character for Oniguruma, and the caller must use the regex.
 */
internal class LiteralAlternation private constructor(
  literals: Array<ByteArray>,
  /** True for the `\b` form. */
  val wordBoundaries: Boolean,
  private val capturing: Boolean,
) {
  /** The literals by their first byte, each list in the order of the alternation. */
  private val literalsByFirstByte: Array<Array<ByteArray>?> = run {
    val buckets = arrayOfNulls<ArrayList<ByteArray>>(128)
    for (literal in literals) {
      buckets.getOrSet(literal[0].toInt()).add(literal)
    }
    Array(128) { first -> buckets[first]?.toTypedArray() }
  }

  /**
   * Searches [bytes] from [startOffset] to the end.
   * The bytes before [startOffset] take part in the `\b` check, as in a regex search.
   */
  fun search(bytes: ByteArray, startOffset: Int): MatchData {
    val length = bytes.size
    var position = startOffset
    while (position < length) {
      val first = bytes[position].toInt()
      if (wordBoundaries) {
        if (!isWordByte(first)) {
          position++
          continue
        }
        val end = wordEnd(bytes, position)
        if (position == 0 || !isWordByte(bytes[position - 1].toInt())) {
          val candidates = if (first >= 0) literalsByFirstByte[first] else null
          if (candidates != null) {
            for (literal in candidates) {
              if (end - position == literal.size && startsWith(bytes, position, literal)) {
                return matchData(position, end)
              }
            }
          }
        }
        // no word starts inside the word
        position = end
      }
      else {
        val candidates = if (first >= 0) literalsByFirstByte[first] else null
        if (candidates != null) {
          for (literal in candidates) {
            if (startsWith(bytes, position, literal)) {
              return matchData(position, position + literal.size)
            }
          }
        }
        position++
      }
    }
    return MatchData.NOT_MATCHED
  }

  private fun matchData(start: Int, end: Int): MatchData {
    return MatchData(true, if (capturing) intArrayOf(start, end, start, end) else intArrayOf(start, end))
  }

  companion object {
    /** Returns the literal form of [pattern], or null when the pattern has another form. */
    fun of(pattern: CharSequence): LiteralAlternation? {
      var text = pattern.toString()
      val wordBoundaries = text.startsWith("\\b") && text.endsWith("\\b") && text.length > 4
      if (wordBoundaries) {
        text = text.substring(2, text.length - 2)
      }
      val capturing: Boolean
      val body: String
      when {
        text.startsWith("(?:") && text.endsWith(")") -> {
          capturing = false
          body = text.substring(3, text.length - 1)
        }
        text.startsWith("(") && text.endsWith(")") && !text.startsWith("(?") -> {
          capturing = true
          body = text.substring(1, text.length - 1)
        }
        else -> return null
      }
      val literals = ArrayList<ByteArray>()
      val current = StringBuilder()
      var i = 0
      while (i <= body.length) {
        val c = if (i < body.length) body[i] else '|'
        when {
          c == '|' -> {
            if (current.isEmpty()) return null
            literals.add(current.toString().encodeToByteArray())
            current.setLength(0)
          }
          c == '\\' -> {
            val next = body.getOrNull(i + 1) ?: return null
            if (next !in ESCAPED_LITERALS) return null
            current.append(next)
            i++
          }
          c.code in 0x21..0x7E && !isMetaCharacter(c) -> current.append(c)
          else -> return null
        }
        i++
      }
      if (wordBoundaries && literals.any { literal -> literal.any { !isWordByte(it.toInt()) } }) {
        return null
      }
      return LiteralAlternation(literals.toTypedArray(), wordBoundaries, capturing)
    }

    /**
     * The punctuation characters that a backslash makes literal in the Ruby syntax of Oniguruma.
     * The set leaves out `<`, `>`, `` ` `` and `'`: other syntaxes give them a meaning after a backslash.
     */
    private const val ESCAPED_LITERALS = "\\-+*?.|()[]{}^$/:=!&%#@~,;\""

    /** The characters with a meaning in a regex outside a character class. An unescaped one ends the literal form. */
    private fun isMetaCharacter(c: Char): Boolean {
      return c in "\\^$.|?*+()[]{}"
    }
  }
}

private fun Array<ArrayList<ByteArray>?>.getOrSet(index: Int): ArrayList<ByteArray> {
  return this[index] ?: ArrayList<ByteArray>().also { this[index] = it }
}

private fun isWordByte(c: Int): Boolean {
  return c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == '_'.code
}

private fun wordEnd(bytes: ByteArray, start: Int): Int {
  var end = start
  while (end < bytes.size && isWordByte(bytes[end].toInt())) end++
  return end
}

private fun startsWith(bytes: ByteArray, offset: Int, literal: ByteArray): Boolean {
  if (offset + literal.size > bytes.size) return false
  for (i in literal.indices) {
    if (bytes[offset + i] != literal[i]) return false
  }
  return true
}
