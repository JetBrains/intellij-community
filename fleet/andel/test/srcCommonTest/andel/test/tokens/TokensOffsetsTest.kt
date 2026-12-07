package andel.test.tokens

import andel.test.tokens.TestTokenType.A
import andel.test.tokens.TestTokenType.B
import andel.test.tokens.TestTokenType.C
import andel.test.tokens.TestTokenType.D
import andel.test.tokens.TestTokenType.E
import andel.tokens.Token2
import andel.tokens.Tokens
import andel.tokens.replaceTokensInRange
import andel.tokens.tokenIndex
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.asserter

class TokensOffsetsTest {

  // Before:
  //  | A |   B   | C |
  //          ^
  // After:
  //  | A |  B |  D  | B  | C |
  @Test
  fun `in token, from == to`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(3, 3, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 2, B)
      token(length = 3, D)
      token(length = 2, B)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   | C |
  //      ^___^
  // After:
  //  | A |  D  | B  | C |
  @Test
  fun `in token, from == token_start`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(1, 3, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 3, D)
      token(length = 2, B)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   | C |
  //          ^___^
  // After:
  //  | A |  B |  D  | C |
  @Test
  fun `in token, to == token_end`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(3, 5, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 2, B)
      token(length = 3, D)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   | C |
  //         ^_^
  // After:
  //  | A |  B |  D  | B | C |
  @Test
  fun `in token, replace in a middle`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(3, 4, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 2, B)
      token(length = 3, D)
      token(length = 1, B)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   | C |
  //      ^_______^
  // After:
  //  | A |  D  | C |
  @Test
  fun `in token, from == token_start && to == token_end`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(1, 5, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 3, D)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   | C |
  //  ^
  // After:
  //  |  D  | A |   B   | C |
  @Test
  fun `between tokens, to == 0`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(0, 0, listOf(3 to D))
    check {
      token(length = 3, D)
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   | C |
  //                  ^
  // After:
  //  | A |   B   | C |  D  |
  @Test
  fun `between tokens, from == char_count`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(6, 6, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
      token(length = 3, D)
    }
  }

  // Before:
  //          | A |   B   | C |
  //  ^
  // After:
  //          |  D  | A |   B   | C |
  @Test
  fun `between tokens, out of bounds (from left)`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(-10, -5, listOf(3 to D))
    check {
      token(length = 3, D)
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   | C |
  //                             ^
  // After:
  //  | A |   B   | C |  D  |
  @Test
  fun `between tokens, out of bounds (from right)`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(40, 42, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
      token(length = 3, D)
    }
  }

  // Before:
  //  | A |   B   | C |
  //      ^
  // After:
  //  | A |  D  |   B   | C |
  @Test
  fun `between tokens, from == to`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 1, C)
    }
    replace(1, 1, listOf(3 to D))
    check {
      token(length = 1, A)
      token(length = 3, D)
      token(length = 4, B)
      token(length = 1, C)
    }
  }

  // Before:
  //  | A |   B   |  C  | D |
  //           ^_________^
  // After:
  //  | A |  B |  E  |  C  | D |
  @Test
  fun `between tokens, split left`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 3, C)
      token(length = 1, D)
    }
    replace(3, 8, listOf(2 to E))
    check {
      token(length = 1, A)
      token(length = 2, B)
      token(length = 2, E)
      token(length = 1, D)
    }
  }

  // Before:
  //  | A |   B   |  C  | D |
  //      ^_________^
  // After:
  //  | A |  E  | C  | D |
  @Test
  fun `between tokens, split right`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 3, C)
      token(length = 1, D)
    }
    replace(1, 6, listOf(2 to E))
    check {
      token(length = 1, A)
      token(length = 2, E)
      token(length = 2, C)
      token(length = 1, D)
    }
  }

  // Before:
  //  | A |   B   |  C  | D |
  //           ^_____^
  // After:
  //  | A |  B |  E  | C | D |
  @Test
  fun `between tokens, split both`() = doTest {
    setup {
      token(length = 1, A)
      token(length = 4, B)
      token(length = 3, C)
      token(length = 1, D)
    }
    replace(2, 6, listOf(2 to E))
    check {
      token(length = 1, A)
      token(length = 1, B)
      token(length = 2, E)
      token(length = 2, C)
      token(length = 1, D)
    }
  }

  private interface TerminalTokensTestScope {
    fun setup(initial: Tokens<TestTokenType>)
    fun replace(from: Int, to: Int, tokens: List<Pair<Int, TestTokenType>>)
    fun check(expected: Tokens<TestTokenType>)
  }

  private fun TerminalTokensTestScope.setup(builder: TokensBuilder.() -> Unit) =
    setup(buildTokens(builder))
  
  private fun TerminalTokensTestScope.check(builder: TokensBuilder.() -> Unit) =
    check(buildTokens(builder))

  private fun doTest(body: TerminalTokensTestScope.() -> Unit) {
    var state: Tokens<TestTokenType>? = null
    val scope = object : TerminalTokensTestScope {
      override fun setup(initial: Tokens<TestTokenType>) {
        require(state == null) { "state already initialized" }
        state = initial
      }

      override fun replace(from: Int, to: Int, tokens: List<Pair<Int, TestTokenType>>) {
        assertNotNull(state, "state not initialized")
        state = state!!.replaceTokensInRange(from, to, tokens.map { Token2(it.first, it.second, false, false) })
      }

      override fun check(expected: Tokens<TestTokenType>) {
        assertNotNull(state, "state not initialized")
        val exp = expected.dump()
        val act = state.dump()
        asserter.assertTrue({
          """
            Tokens<TestTokenType> different from expected one
            Expected:
              $exp
            Actual:
              $act
          """.trimIndent()
        }, exp == act)
      }

      private fun Tokens<TestTokenType>.dump(): List<TestToken> {
        val view = view()
        return (0 until tokenCount).map {
          val len = view.tokenEnd(it.tokenIndex) - view.tokenStart(it.tokenIndex)
          val lexeme = view.tokenType(it.tokenIndex)
          TestToken(len, lexeme)
        }
      }
    }
    scope.body()
  }
}

private interface TokensBuilder {
  fun token(length: Int, token: TestTokenType)
}

private fun buildTokens(f: TokensBuilder.() -> Unit): Tokens<TestTokenType> {
  val tokens = mutableListOf<Token2<TestTokenType>>()
  val builder = object : TokensBuilder {
    override fun token(length: Int, token: TestTokenType) {
      tokens.add(Token2(length, token, false, false))
    }
  }
  builder.f()
  return Tokens.fromTokens(tokens.asSequence())
}

private data class TestToken(val length: Int, val token: TestTokenType) {
  override fun toString(): String {
    return "(len=$length, token=$token))"
  }
}

private enum class TestTokenType {
  A, B, C, D, E, F, X, Y, Z
}