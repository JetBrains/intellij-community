package fleet.util.test

import fleet.util.convertGlobToRegEx
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlobTest {
  private fun regexOf(glob: String): Regex = Regex(buildString { convertGlobToRegEx(glob, mutableListOf(), this) })

  private fun windowsRegexOf(glob: String): Regex = Regex(buildString { convertGlobToRegEx(glob, mutableListOf(), this, '\\') })

  @Test
  fun doNotMatchSeparatorByQuestionMark() {
    val regex = regexOf("a?b")
    assertFalse(regex.matches("a/b"))
    assertTrue(regex.matches("axb"))
  }

  @Test
  fun doNotMatchSeparatorByDoubleWildcard() {
    val regex = regexOf("foo**bar")
    assertFalse(regex.matches("foo/x/bar"))
    assertTrue(regex.matches("fooXbar"))
  }

  @Test
  fun skipSeparatorWhileMatchingDoubleWildcard() {
    val regex = regexOf("foo/**/bar")
    assertTrue(regex.matches("foo/bar"))
    assertTrue(regex.matches("foo/x/bar"))
    assertTrue(regex.matches("foo/x/y/bar"))
  }

  @Test
  fun skipSeparatorWhileMatchingDoubleWildcardAtTheBeginning() {
    val regex = regexOf("**/foo")
    assertTrue(regex.matches("foo"))
    assertTrue(regex.matches("a/b/foo"))
  }

  @Test
  fun doubleWildcardMatchesAbsolutePathPrefix() {
    // globToRegex prepends "**/" and FSD matches the result against an absolute path (leading separator)
    val regex = regexOf("**/4/1")
    assertTrue(regex.matches("/root/4/1")) // ** crosses the leading slash
    assertTrue(regex.matches("4/1"))       // ** also matches zero leading segments
    assertFalse(regex.matches("/root/4/2"))
  }

  @Test
  fun singleWildcardDoesNotCrossSeparator() {
    val regex = regexOf("*.kt")
    assertTrue(regex.matches("a.kt"))
    assertFalse(regex.matches("dir/a.kt"))
  }

  @Test
  fun bracketsAndBracesStillWork() {
    assertTrue(regexOf("[abc].kt").matches("b.kt"))
    assertFalse(regexOf("[abc].kt").matches("d.kt"))
    assertTrue(regexOf("file.{kt,java}").matches("file.java"))
    assertFalse(regexOf("file.{kt,java}").matches("file.py"))
  }

  @Test
  fun singleWildcardDoesNotCrossWindowsSeparator() {
    val regex = windowsRegexOf("*.log")
    assertTrue(regex.matches("a.log"))
    assertFalse(regex.matches("sub\\c.log"))
  }

  @Test
  fun doNotMatchWindowsSeparatorByQuestionMark() {
    val regex = windowsRegexOf("a?b")
    assertFalse(regex.matches("a\\b"))
    assertTrue(regex.matches("axb"))
  }

  @Test
  fun matchWindowsSeparatorBetweenComponents() {
    val regex = windowsRegexOf("*\\*.txt")
    assertTrue(regex.matches("sub\\d.txt"))
    assertFalse(regex.matches("nested\\deep\\e.txt"))
  }

  @Test
  fun skipWindowsSeparatorWhileMatchingDoubleWildcard() {
    assertTrue(windowsRegexOf("foo\\**\\bar").matches("foo\\bar"))
    assertTrue(windowsRegexOf("foo\\**\\bar").matches("foo\\x\\y\\bar"))
    val leading = windowsRegexOf("**\\*.log")
    assertTrue(leading.matches("a.log"))
    assertTrue(leading.matches("linked-dir\\from-link.log"))
  }

  @Test
  fun bracesKeepThePathSeparatorOfTheOuterGlob() {
    // a single-choice brace recurses into convertGlobToRegEx; the separator must be carried over
    val regex = windowsRegexOf("{*.log}")
    assertTrue(regex.matches("{a.log}"))
    assertFalse(regex.matches("{sub\\c.log}"))
  }
}
