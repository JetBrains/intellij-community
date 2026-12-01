package org.jetbrains.plugins.textmate.regex

/**
 * A set of UTF-8 bytes: one bit for each ASCII byte, and one bit for all bytes from 0x80 to 0xFF.
 */
internal class TextMateByteSet(val low: Long, val high: Long, val nonAscii: Boolean) {
  fun intersects(other: TextMateByteSet): Boolean {
    return low and other.low != 0L || high and other.high != 0L || nonAscii && other.nonAscii
  }

  companion object {
    fun of(bytes: ByteArray): TextMateByteSet {
      var low = 0L
      var high = 0L
      var nonAscii = false
      for (b in bytes) {
        val code = b.toInt()
        when {
          code < 0 -> nonAscii = true
          code < 64 -> low = low or (1L shl code)
          else -> high = high or (1L shl (code - 64))
        }
      }
      return TextMateByteSet(low, high, nonAscii)
    }
  }
}

/**
 * Finds the bytes that can start a match of a regex, from the pattern text alone.
 *
 * A match consumes at least one character, and its first consumed character starts with a byte of the set.
 * With `\K`, the reported match can start after that character, but the line still holds it.
 * So a line that holds no byte of the set holds no match. The lexer then skips the search.
 *
 * The analysis is conservative. A construct that it does not know gives no set, and then the lexer always searches.
 * A pattern that can match an empty string also gives no set, because an empty match needs no byte.
 */
internal object RegexFirstBytes {
  /** Returns the set of the possible first bytes of a match, or null when any byte can start a match. */
  fun of(pattern: CharSequence): TextMateByteSet? {
    return try {
      val parser = Parser(pattern)
      val first = parser.alternation()
      if (parser.position != pattern.length || first.nullable || first.any) null else first.toByteSet()
    }
    catch (_: UnknownConstruct) {
      null
    }
  }

  /** Stops the analysis at a construct that it does not know. It is thrown only while a rule compiles. */
  private class UnknownConstruct : RuntimeException()

  private class First {
    var low = 0L
    var high = 0L
    var nonAscii = false
    var any = false
    var nullable = false

    fun addAscii(code: Int) {
      if (code < 64) low = low or (1L shl code) else high = high or (1L shl (code - 64))
    }

    fun addChar(c: Char) {
      if (c.code < 128) addAscii(c.code) else nonAscii = true
    }

    fun addRange(from: Char, to: Char) {
      if (from > to) throw UnknownConstruct()
      var c = from.code
      while (c <= to.code && c < 128) {
        addAscii(c)
        c++
      }
      if (to.code >= 128) nonAscii = true
    }

    fun addAll(other: First) {
      low = low or other.low
      high = high or other.high
      nonAscii = nonAscii || other.nonAscii
      any = any || other.any
    }

    fun toByteSet(): TextMateByteSet = TextMateByteSet(low, high, nonAscii)
  }

  private class Parser(private val pattern: CharSequence) {
    var position: Int = 0

    private fun peek(offset: Int = 0): Char? {
      val index = position + offset
      return if (index < pattern.length) pattern[index] else null
    }

    fun alternation(): First {
      val result = First()
      while (true) {
        val alternative = sequence()
        result.addAll(alternative)
        result.nullable = result.nullable || alternative.nullable
        if (peek() == '|') {
          position++
        }
        else {
          return result
        }
      }
    }

    private fun sequence(): First {
      val result = First()
      var prefixNullable = true
      while (true) {
        val c = peek()
        if (c == null || c == '|' || c == ')') {
          break
        }
        val atom = atom()
        val optional = quantifier()
        if (prefixNullable) {
          result.addAll(atom)
          prefixNullable = atom.nullable || optional
        }
      }
      result.nullable = prefixNullable
      return result
    }

    /**
     * Reads the quantifiers after an atom. Returns true when they allow zero repetitions.
     * A lazy `?` suffix also counts as a zero case, which only makes the set larger.
     */
    private fun quantifier(): Boolean {
      var optional = false
      while (true) {
        when (peek()) {
          '*', '?' -> {
            position++
            optional = true
          }
          '+' -> position++
          '{' -> {
            val minimum = intervalMinimum() ?: return optional
            if (minimum == 0) optional = true
          }
          else -> return optional
        }
      }
    }

    /**
     * Reads `{n}`, `{n,}` or `{n,m}` and returns the minimum.
     * Returns null and reads nothing when the brace starts no interval: Oniguruma then reads it as a literal.
     * The form `{,m}` is not known to the analysis.
     */
    private fun intervalMinimum(): Int? {
      var i = position + 1
      if (i < pattern.length && pattern[i] == ',') throw UnknownConstruct()
      while (i < pattern.length && pattern[i].isAsciiDigit()) i++
      if (i == position + 1) return null
      val minimum = pattern.subSequence(position + 1, i).toString().toIntOrNull() ?: throw UnknownConstruct()
      if (i < pattern.length && pattern[i] == ',') {
        i++
        while (i < pattern.length && pattern[i].isAsciiDigit()) i++
      }
      if (i >= pattern.length || pattern[i] != '}') return null
      position = i + 1
      return minimum
    }

    private fun atom(): First {
      val result = First()
      val c = pattern[position]
      when (c) {
        '\\' -> escape(result)
        '[' -> characterClass(result)
        '(' -> group(result)
        '.' -> {
          position++
          result.any = true
        }
        '^', '$' -> {
          position++
          result.nullable = true
        }
        '*', '+', '?' -> throw UnknownConstruct()
        else -> {
          position++
          if (c.isSurrogate()) {
            // a lone surrogate encodes as `?` in UTF-8, so only a whole pair is a known non-ASCII character
            if (!c.isHighSurrogate() || peek()?.isLowSurrogate() != true) throw UnknownConstruct()
            position++
          }
          result.addChar(c)
        }
      }
      return result
    }

    private fun escape(result: First) {
      val next = peek(1) ?: throw UnknownConstruct()
      position += 2
      when (next) {
        'b', 'B', 'A', 'z', 'Z', 'G', 'K' -> result.nullable = true
        'd' -> result.addRange('0', '9')
        'h' -> {
          result.addRange('0', '9')
          result.addRange('a', 'f')
          result.addRange('A', 'F')
        }
        'w' -> {
          result.addRange('0', '9')
          result.addRange('a', 'z')
          result.addRange('A', 'Z')
          result.addChar('_')
          result.nonAscii = true
        }
        's' -> {
          for (space in WHITESPACE) result.addChar(space)
          result.nonAscii = true
        }
        't' -> result.addChar('\t')
        'n' -> result.addChar('\n')
        'r' -> result.addChar('\r')
        'f' -> result.addChar('\u000C')
        'v' -> result.addChar('\u000B')
        'a' -> result.addChar('\u0007')
        'e' -> result.addChar('\u001B')
        else -> {
          if (next.isLetterOrDigit() || next.code >= 128) throw UnknownConstruct()
          result.addChar(next)
        }
      }
    }

    private fun characterClass(result: First) {
      position++
      if (peek() == '^') throw UnknownConstruct()
      var first = true
      while (true) {
        val c = peek() ?: throw UnknownConstruct()
        if (c == ']' && !first) {
          position++
          return
        }
        first = false
        if (c == '[') throw UnknownConstruct()
        if (c == '&' && peek(1) == '&') throw UnknownConstruct()
        val from: Char? = classChar(result)
        if (from != null && peek() == '-' && peek(1) != null && peek(1) != ']') {
          position++
          val to = classChar(result) ?: throw UnknownConstruct()
          result.addRange(from, to)
        }
        else if (from != null) {
          result.addChar(from)
        }
      }
    }

    /** Reads one item of a character class. Returns its character, or null when it was a shorthand class such as `\d`. */
    private fun classChar(result: First): Char? {
      val c = pattern[position]
      if (c.isSurrogate()) {
        // a surrogate pair is one character, and the analysis does not know a range of such characters
        if (!c.isHighSurrogate() || peek(1)?.isLowSurrogate() != true || peek(2) == '-') throw UnknownConstruct()
        position += 2
        result.nonAscii = true
        return null
      }
      if (c != '\\') {
        position++
        return c
      }
      val next = peek(1) ?: throw UnknownConstruct()
      return when (next) {
        'd', 'h', 'w', 's' -> {
          escape(result)
          null
        }
        't' -> { position += 2; '\t' }
        'n' -> { position += 2; '\n' }
        'r' -> { position += 2; '\r' }
        'f' -> { position += 2; '\u000C' }
        'v' -> { position += 2; '\u000B' }
        'a' -> { position += 2; '\u0007' }
        'e' -> { position += 2; '\u001B' }
        else -> {
          if (next.isLetterOrDigit() || next.code >= 128) throw UnknownConstruct()
          position += 2
          next
        }
      }
    }

    private fun group(result: First) {
      position++
      if (peek() == '?') {
        when (peek(1)) {
          ':', '>' -> position += 2
          '=', '!' -> {
            position += 2
            skipGroupBody()
            result.nullable = true
            return
          }
          '<' -> when (peek(2)) {
            '=', '!' -> {
              position += 3
              skipGroupBody()
              result.nullable = true
              return
            }
            else -> {
              // a named group
              position += 2
              skipGroupName('>')
            }
          }
          '\'' -> {
            position += 2
            skipGroupName('\'')
          }
          else -> throw UnknownConstruct()
        }
      }
      val body = alternation()
      if (peek() != ')') throw UnknownConstruct()
      position++
      result.addAll(body)
      result.nullable = body.nullable
    }

    private fun skipGroupName(terminator: Char) {
      while (true) {
        val c = peek() ?: throw UnknownConstruct()
        position++
        if (c == terminator) return
        if (!c.isLetterOrDigit() && c != '_') throw UnknownConstruct()
      }
    }

    /** Skips a lookaround body. Its content takes no part in the first bytes, but it must still parse. */
    private fun skipGroupBody() {
      alternation()
      if (peek() != ')') throw UnknownConstruct()
      position++
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'
  }

  private const val WHITESPACE = " \t\n\r\u000B\u000C"
}
