// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.analysisignore

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The format of a `.analysisignore` file, which is the format of a `.gitignore` file within one file. It holds `*`, `?`, `**`, the
 * negation, the class of characters and the escape, and it leaves out a class by name, as `[:digit:]`. Every expectation of a pattern
 * that the format holds is what `git check-ignore` answers for the same pattern and the same path.
 */
class AnalysisIgnorePatternTest {

  // -----------------------------------------------------------------------------------------------------------------------------------
  // Where a pattern matches
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `a pattern without a slash matches at any level`() {
    val matcher = matcherOf("build")

    assertTrue(matcher.excludes("build"))
    assertTrue(matcher.excludes("sub/build"))
    assertTrue(matcher.excludes("a/b/c/build"))
    // Everything below an excluded directory goes with it.
    assertTrue(matcher.excludes("build/keep", isDirectory = false))
    assertFalse(matcher.excludes("builds"))
  }

  @Test
  fun `a slash in the middle ties the pattern to the directory of the file`() {
    val matcher = matcherOf("doc/frotz/")

    // The example of the documentation of git: 'doc/frotz/' matches 'doc/frotz' and not 'a/doc/frotz'.
    assertTrue(matcher.excludes("doc/frotz"))
    assertFalse(matcher.excludes("a/doc/frotz"))
  }

  @Test
  fun `a leading slash ties the pattern to the directory of the file`() {
    val matcher = matcherOf("/build")

    assertTrue(matcher.excludes("build"))
    assertFalse(matcher.excludes("sub/build"))
  }

  @Test
  fun `a pattern that ends with a slash matches a directory only`() {
    val matcher = matcherOf("frotz/")

    // The other half of the example of git: 'frotz/' matches 'frotz' and 'a/frotz', as long as they are directories.
    assertTrue(matcher.excludes("frotz"))
    assertTrue(matcher.excludes("a/frotz"))
    assertFalse(matcher.excludes("frotz", isDirectory = false))
    assertFalse(matcher.excludes("a/frotz", isDirectory = false))
  }

  @Test
  fun `a pattern without a trailing slash matches a file and a directory alike`() {
    val matcher = matcherOf("out")

    assertTrue(matcher.excludes("out"))
    assertTrue(matcher.excludes("out", isDirectory = false))
  }

  @Test
  fun `the directory of the file itself is never excluded`() {
    // A '*' takes everything below the directory that declares it, and that directory is not below itself.
    assertFalse(matcherOf("*").isExcluded("", isDirectory = true))
    assertFalse(matcherOf("**").isExcluded("", isDirectory = true))
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The wildcards
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `an asterisk matches anything but a slash`() {
    val anyLog = matcherOf("*.log")
    assertTrue(anyLog.excludes("a.log", isDirectory = false))
    assertTrue(anyLog.excludes("sub/a.log", isDirectory = false))

    val logsOfDocs = matcherOf("docs/*.log")
    assertTrue(logsOfDocs.excludes("docs/a.log", isDirectory = false))
    // The asterisk stops at the slash, and thus this one names a file of 'docs' and not of a directory below it.
    assertFalse(logsOfDocs.excludes("docs/sub/a.log", isDirectory = false))
  }

  @Test
  fun `a question mark matches one character but a slash`() {
    val matcher = matcherOf("?.log")

    assertTrue(matcher.excludes("a.log", isDirectory = false))
    assertFalse(matcher.excludes("ab.log", isDirectory = false))
    assertFalse(matcher.excludes(".log", isDirectory = false))
  }

  @Test
  fun `a leading double asterisk matches in all directories`() {
    // The documentation of git: '**/foo' matches 'foo' anywhere, the same as the pattern 'foo'.
    val foo = matcherOf("**/foo")
    assertTrue(foo.excludes("foo"))
    assertTrue(foo.excludes("a/foo"))
    assertTrue(foo.excludes("a/b/foo"))

    // '**/foo/bar' matches 'bar' anywhere that is directly under 'foo'.
    val fooBar = matcherOf("**/foo/bar")
    assertTrue(fooBar.excludes("foo/bar"))
    assertTrue(fooBar.excludes("a/foo/bar"))
    assertFalse(fooBar.excludes("a/foo/b/bar"))
    assertFalse(fooBar.excludes("bar"))
  }

  @Test
  fun `a trailing double asterisk matches everything inside`() {
    val matcher = matcherOf("abc/**")

    assertTrue(matcher.excludes("abc/x"))
    assertTrue(matcher.excludes("abc/x/y"))
    // 'abc' itself stays: the pattern names what is inside it.
    assertFalse(matcher.excludes("abc"))
  }

  @Test
  fun `a double asterisk between two slashes matches zero or more directories`() {
    val matcher = matcherOf("a/**/b")

    assertTrue(matcher.excludes("a/b"))
    assertTrue(matcher.excludes("a/x/b"))
    assertTrue(matcher.excludes("a/x/y/b"))
    assertFalse(matcher.excludes("b"))
    assertFalse(matcher.excludes("x/a/b"))
  }

  @Test
  fun `each double asterisk of several takes zero or more directories`() {
    val matcher = matcherOf("a/**/b/**/c")

    assertTrue(matcher.excludes("a/b/c"))
    assertTrue(matcher.excludes("a/x/b/y/c"))
    assertTrue(matcher.excludes("a/x/y/b/c"))
    assertFalse(matcher.excludes("a/c"))
    assertFalse(matcher.excludes("a/b"))
    assertFalse(matcher.excludes("x/a/b/c"))
  }

  @Test
  fun `a double asterisk on both sides of a name matches everything inside that name anywhere`() {
    val matcher = matcherOf("**/a/**")

    assertTrue(matcher.excludes("a/y"))
    assertTrue(matcher.excludes("x/a/y"))
    assertTrue(matcher.excludes("x/a/y/z"))
    // 'a' itself stays wherever it is: the pattern names what is inside it.
    assertFalse(matcher.excludes("a"))
    assertFalse(matcher.excludes("x/a"))
  }

  @Test
  fun `a slash and a double asterisk match everything below the directory of the file`() {
    val matcher = matcherOf("/**")

    assertTrue(matcher.excludes("a"))
    assertTrue(matcher.excludes("a/b"))
    assertTrue(matcher.excludes("a.txt", isDirectory = false))
    assertFalse(matcher.isExcluded("", isDirectory = true))
  }

  @Test
  fun `an asterisk between two slashes matches one directory`() {
    val matcher = matcherOf("a/*/b")

    assertTrue(matcher.excludes("a/x/b"))
    assertFalse(matcher.excludes("a/b"))
    assertFalse(matcher.excludes("a/x/y/b"))
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The lines that the format leaves out
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `a line that the format leaves out matches nothing`() {
    // A '!' alone, a class that no ']' closes, a class by name, a reversed range, an escape of nothing or of a slash, and a run of
    // asterisks that fills no whole component of the path. This format names the line in the log and matches nothing.
    val lines = listOf(
      "!", "[a-z.txt", "a[b/c]d", "[[:digit:]].txt", "[z-a].txt", """foo\""", """a\/b""",
      "a**b", "a***b", "**a", "a**", "a/***/b", "!a**b",
    )

    for (line in lines) {
      assertNotNull(reasonOf(line), line)
      assertEquals(emptyList<String>(), storedSourcesOf(line), line)
      assertFalse(matcherOf(line).excludes(line), line)
    }
  }

  @Test
  fun `each line that the format leaves out names its own reason`() {
    assertEquals(AnalysisIgnoreUnsupported.Negation, reasonOf("!"))
    assertEquals(AnalysisIgnoreUnsupported.CharacterClass, reasonOf("[a-z.txt"))
    assertEquals(AnalysisIgnoreUnsupported.CharacterClass, reasonOf("[[:digit:]].txt"))
    assertEquals(AnalysisIgnoreUnsupported.CharacterClass, reasonOf("[z-a].txt"))
    assertEquals(AnalysisIgnoreUnsupported.Escape, reasonOf("""foo\"""))
    assertEquals(AnalysisIgnoreUnsupported.Escape, reasonOf("""a\/b"""))
    // The count tells one run of asterisks from another, which a boolean could not do.
    assertEquals(AnalysisIgnoreUnsupported.AsteriskRun(3), reasonOf("a***b"))
    assertEquals(AnalysisIgnoreUnsupported.PartialDoubleAsterisk, reasonOf("a**b"))
    // A negated line answers for the pattern after its '!'.
    assertEquals(AnalysisIgnoreUnsupported.PartialDoubleAsterisk, reasonOf("!a**b"))
    assertEquals(AnalysisIgnoreUnsupported.SeparatorsOnly, reasonOf("!/"))
  }

  @Test
  fun `the format holds every wildcard that it names`() {
    val lines = listOf(
      "*", "**", "*.log", "a?c", "a*b", "**/foo", "a/**/b", "abc/**", "/**", "build/", "docs/gen", "a]b",
      "!keep.log", "!/build", "[a-z].txt", "[!0-9].txt", "[^0-9].txt", "[]a].txt", """nested\dir""", """\*literal""", """\!a""", """\#a""",
    )
    for (line in lines) {
      assertEquals(null, reasonOf(line), line)
      assertEquals(line, AnalysisIgnorePattern.compile(line, caseSensitive = true).source, line)
    }
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The negation
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `a negated pattern includes again what an earlier pattern excludes`() {
    val matcher = matcherOf("*.log", "!keep.log")

    assertTrue(matcher.excludes("a.log", isDirectory = false))
    assertTrue(matcher.excludes("sub/a.log", isDirectory = false))
    assertFalse(matcher.excludes("keep.log", isDirectory = false))
    assertFalse(matcher.excludes("sub/keep.log", isDirectory = false))
    assertTrue(AnalysisIgnorePattern.compile("!keep.log", caseSensitive = true).negated)
  }

  @Test
  fun `the last pattern that matches a path decides`() {
    assertTrue(matcherOf("*.log", "!keep.log", "keep.log").excludes("keep.log", isDirectory = false))
    // A negation before the pattern that it would undo does nothing.
    assertTrue(matcherOf("!keep.log", "*.log").excludes("keep.log", isDirectory = false))
    // A negation alone excludes nothing.
    assertFalse(matcherOf("!keep.log").excludes("keep.log", isDirectory = false))
  }

  @Test
  fun `a path below an excluded directory cannot be included again`() {
    // The documentation of git: it is not possible to include a file again if a parent directory of that file is excluded.
    val directory = matcherOf("build/", "!build/keep")
    assertTrue(directory.excludes("build/keep", isDirectory = false))

    // A pattern for what is inside the directory leaves the directory itself in, and thus a negation can take a path back.
    val inside = matcherOf("build/*", "!build/keep")
    assertFalse(inside.excludes("build"))
    assertTrue(inside.excludes("build/other", isDirectory = false))
    assertFalse(inside.excludes("build/keep", isDirectory = false))
    assertFalse(inside.excludes("build/keep/deeper", isDirectory = false))
  }

  @Test
  fun `a negated pattern with a trailing slash includes a directory only`() {
    val matcher = matcherOf("gen*", "!generated/")

    assertFalse(matcher.excludes("generated"))
    assertTrue(matcher.excludes("generated", isDirectory = false))
    assertTrue(matcher.excludes("gen"))
  }

  @Test
  fun `a negation works with an anchored path and with a double asterisk`() {
    val matcher = matcherOf("/docs/**", "!/docs/api", "!/docs/api/**", "**/keep", "!x/**/keep")

    assertTrue(matcher.excludes("docs/guide"))
    assertFalse(matcher.excludes("docs/api"))
    assertFalse(matcher.excludes("docs/api/v1/index.html", isDirectory = false))
    assertTrue(matcher.excludes("a/keep"))
    assertFalse(matcher.excludes("x/keep"))
    assertFalse(matcher.excludes("x/y/keep"))
  }

  @Test
  fun `a negated pattern names no path to exclude`() {
    assertNull(AnalysisIgnorePattern.compile("!/a/b", caseSensitive = true).literalPath)
  }

  @Test
  fun `an escaped exclamation mark or hash starts a name`() {
    assertEquals(listOf("""\!important""", """\#notes"""), sourcesOf("""\!important""", """\#notes"""))

    val matcher = matcherOf("""\!important""", """\#notes""")
    assertTrue(matcher.excludes("!important"))
    assertTrue(matcher.excludes("#notes"))
    assertFalse(matcher.excludes("important"))
    assertFalse(AnalysisIgnorePattern.compile("""\!important""", caseSensitive = true).negated)
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The class of characters
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `a class matches one character of the class`() {
    val matcher = matcherOf("log[0-9].txt")

    assertTrue(matcher.excludes("log1.txt", isDirectory = false))
    assertFalse(matcher.excludes("logA.txt", isDirectory = false))
    assertFalse(matcher.excludes("log10.txt", isDirectory = false))
    assertFalse(matcher.excludes("log.txt", isDirectory = false))

    val members = matcherOf("[abc]x")
    assertTrue(members.excludes("bx"))
    assertFalse(members.excludes("dx"))
  }

  @Test
  fun `a class that starts with an exclamation mark or a caret matches every other character`() {
    for (pattern in listOf("[!a-z]*", "[^a-z]*")) {
      val matcher = matcherOf(pattern)

      assertTrue(matcher.excludes("Build"), pattern)
      assertTrue(matcher.excludes("_tmp"), pattern)
      assertFalse(matcher.excludes("build"), pattern)
    }
  }

  @Test
  fun `a closing bracket right after the opening one is a member`() {
    val matcher = matcherOf("[]a]x")
    assertTrue(matcher.excludes("]x"))
    assertTrue(matcher.excludes("ax"))
    assertFalse(matcher.excludes("bx"))

    val negated = matcherOf("[!]]x")
    assertFalse(negated.excludes("]x"))
    assertTrue(negated.excludes("ax"))
  }

  @Test
  fun `a dash at either end of a class means itself`() {
    for (pattern in listOf("a[-_]b", "a[_-]b")) {
      val matcher = matcherOf(pattern)

      assertTrue(matcher.excludes("a-b"), pattern)
      assertTrue(matcher.excludes("a_b"), pattern)
      assertFalse(matcher.excludes("a.b"), pattern)
    }
  }

  @Test
  fun `a metacharacter of a regex in a class means itself`() {
    // A '&&' intersects two classes in a regex of Java, and a '^' after the first character, a '[' and a '\' mean something there too.
    val matcher = matcherOf("""[a&&b^[\\]x""")

    for (name in listOf("ax", "&x", "bx", "^x", "[x", """\x""")) {
      assertTrue(matcher.excludes(name), name)
    }
    assertFalse(matcher.excludes("cx"))
  }

  @Test
  fun `a class tells no case apart on a case-insensitive file system`() {
    assertTrue(matcherOf("[a-c]x", caseSensitive = false).excludes("Bx"))
    assertFalse(matcherOf("[a-c]x", caseSensitive = true).excludes("Bx"))
  }

  @Test
  fun `a class makes a pattern match by a regex and not by a path`() {
    assertNull(AnalysisIgnorePattern.compile("/a/[bc]", caseSensitive = true).literalPath)
    assertTrue(matcherOf("/a/[bc]").excludes("a/c"))
    assertFalse(matcherOf("/a/[bc]").excludes("a/[bc]"))
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The escape
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `a backslash takes the next character as itself`() {
    val asterisk = matcherOf("""\*.txt""")
    assertTrue(asterisk.excludes("*.txt", isDirectory = false))
    assertFalse(asterisk.excludes("a.txt", isDirectory = false))

    val question = matcherOf("""a\?""")
    assertTrue(question.excludes("a?"))
    assertFalse(question.excludes("ab"))

    val brackets = matcherOf("""\[draft\]""")
    assertTrue(brackets.excludes("[draft]"))
    assertFalse(brackets.excludes("d"))

    // A backslash before a character that means itself anyway changes nothing.
    assertTrue(matcherOf("""nested\dir""").excludes("nesteddir"))
    // A backslash before a backslash means one backslash.
    assertTrue(matcherOf("""a\\b""").excludes("""a\b"""))
  }

  @Test
  fun `an escape in a pattern with a wildcard`() {
    val matcher = matcherOf("""*\*""", """\**.bak""")

    assertTrue(matcher.excludes("a*"))
    assertFalse(matcher.excludes("ab"))
    assertTrue(matcher.excludes("*1.bak", isDirectory = false))
    assertFalse(matcher.excludes("x.bak", isDirectory = false))
  }

  @Test
  fun `an escaped path without a wildcard still names one path`() {
    assertEquals("docs/[draft]", AnalysisIgnorePattern.compile("""/docs/\[draft\]/""", caseSensitive = true).literalPath)
    assertEquals("a/*", AnalysisIgnorePattern.compile("""a/\*""", caseSensitive = true).literalPath)
  }

  @Test
  fun `a backslash keeps a trailing space`() {
    // git drops the trailing spaces of a line unless a backslash quotes them. Two backslashes are one backslash, and the space goes.
    assertEquals(listOf("""foo\ """, """bar\\"""), sourcesOf("""foo\   """, """bar\\ """))

    assertTrue(matcherOf("""foo\ """).excludes("foo "))
    assertFalse(matcherOf("""foo\ """).excludes("foo"))
    assertTrue(matcherOf("""bar\\ """).excludes("""bar\"""))
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The lines of the file
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `a blank line and a comment line hold no pattern`() {
    assertEquals(emptyList<String>(), sourcesOf("", "   ", "# a comment", "#"))
  }

  @Test
  fun `only the trailing spaces of a line go`() {
    assertEquals(listOf("build", "  build", "  # note"), sourcesOf("build  ", "  build", "  # note"))

    // A leading space is part of the pattern, and thus an indented line names a path that starts with a space, and an indented '#' is a
    // pattern and not a comment.
    assertFalse(matcherOf("  build").excludes("build"))
    assertTrue(matcherOf("  build").excludes("  build"))
  }

  @Test
  fun `a tab is no trailing space`() {
    // git trims a trailing ' ' and nothing else, and thus this pattern names a file whose name ends with a tab, and a line of one tab is a
    // pattern of its own and not a blank line.
    assertEquals(listOf("build\t", "\t"), sourcesOf("build\t", "\t"))
    assertFalse(matcherOf("build\t").excludes("build"))
    assertTrue(matcherOf("build\t").excludes("build\t"))
  }

  @Test
  fun `the line number of a pattern counts every line of the file`() {
    // A warning of the log names the line that the user wrote. The count therefore includes the empty lines and the comment lines, the
    // first line is 1, and a CRLF break counts as one break. AnalysisIgnoreFileReader counts the lines of a file this way.
    val text = "# a comment\r\n\r\n  build/tmp  \r\n!keep\r\n"

    assertEquals(listOf(3 to "  build/tmp", 4 to "!keep"), numberedSourcesOf(text))
  }

  @Test
  fun `a line that names the directory of the file holds no pattern`() {
    // The one gate names such a line in the log, and thus a user who writes it learns that it does nothing. A version of this that let the
    // line through stored it in the entity, where it excluded nothing at all.
    assertEquals(AnalysisIgnoreUnsupported.SeparatorsOnly, reasonOf("/"))
    assertEquals(AnalysisIgnoreUnsupported.SeparatorsOnly, reasonOf("//"))
    assertEquals(emptyList<String>(), storedSourcesOf("/"))
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The file system
  // -----------------------------------------------------------------------------------------------------------------------------------

  @Test
  fun `a case-insensitive file system tells no case apart`() {
    val caseSensitive = matcherOf("Build/", caseSensitive = true)
    assertTrue(caseSensitive.excludes("Build"))
    assertFalse(caseSensitive.excludes("build"))

    // What git does with 'core.ignorecase', which is on by default on Windows and on the usual file system of macOS.
    val caseInsensitive = matcherOf("Build/", caseSensitive = false)
    assertTrue(caseInsensitive.excludes("Build"))
    assertTrue(caseInsensitive.excludes("build"))
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // The tiers of the matcher
  // -----------------------------------------------------------------------------------------------------------------------------------
  //
  // A regex is the last resort. Every expectation here holds whichever tier the pattern picks, and thus these tests say that the cheaper
  // tiers answer what the regex answered.

  @Test
  fun `a name without a wildcard is compared as it is`() {
    val matcher = matcherOf("build")

    assertTrue(matcher.excludes("build"))
    assertFalse(matcher.excludes("Build"))
    assertFalse(matcher.excludes("builds"))
    assertFalse(matcher.excludes("rebuild"))
  }

  @Test
  fun `one asterisk at either end matches a prefix, a suffix or an infix`() {
    val suffix = matcherOf("*.log")
    assertTrue(suffix.excludes("a.log", isDirectory = false))
    // An asterisk matches nothing at all as well as something.
    assertTrue(suffix.excludes(".log", isDirectory = false))
    assertFalse(suffix.excludes("a.LOG", isDirectory = false))
    assertFalse(suffix.excludes("log", isDirectory = false))

    val prefix = matcherOf("pre*")
    assertTrue(prefix.excludes("pre"))
    assertTrue(prefix.excludes("prefix"))
    assertFalse(prefix.excludes("Prefix"))
    assertFalse(prefix.excludes("apre"))

    val infix = matcherOf("*mid*")
    assertTrue(infix.excludes("mid"))
    assertTrue(infix.excludes("amidb"))
    assertFalse(infix.excludes("aMIDb"))
    assertFalse(infix.excludes("mad"))
  }

  @Test
  fun `an anchored path without a wildcard is compared as it is`() {
    val matcher = matcherOf("docs/generated/")

    assertTrue(matcher.excludes("docs/generated"))
    assertFalse(matcher.excludes("docs/Generated"))
    assertFalse(matcher.excludes("a/docs/generated"))
    assertFalse(matcher.excludes("docs/generated2"))
  }

  @Test
  fun `an anchored path without a wildcard names one path`() {
    // The index excludes such a path by its URL, and no condition sees it.
    assertEquals("a/b", AnalysisIgnorePattern.compile("/a/b/", caseSensitive = true).literalPath)
    assertEquals("a/b", AnalysisIgnorePattern.compile("a/b", caseSensitive = true).literalPath)
    assertEquals("dist", AnalysisIgnorePattern.compile("/dist", caseSensitive = true).literalPath)

    // A wildcard, a name at any level, an empty component, and a component that means the directory itself or the one above.
    for (pattern in listOf("a/*/b", "a/**", "**/a/b", "build", "*.log", "a//b", "./a", "a/../b")) {
      assertNull(AnalysisIgnorePattern.compile(pattern, caseSensitive = true).literalPath, pattern)
    }
  }

  @Test
  fun `a leading double asterisk before one name matches by that name`() {
    for (pattern in listOf("**/foo", "/**/foo")) {
      val compiled = AnalysisIgnorePattern.compile(pattern, caseSensitive = true)
      assertFalse(compiled.anchored, pattern)

      val matcher = matcherOf(pattern)
      assertTrue(matcher.excludes("foo"), pattern)
      assertTrue(matcher.excludes("a/b/foo"), pattern)
      assertFalse(matcher.excludes("foobar"), pattern)
    }
  }

  @Test
  fun `a pattern of asterisks alone takes every name`() {
    for (pattern in listOf("*", "**")) {
      val matcher = matcherOf(pattern)

      assertTrue(matcher.excludes("anything"), pattern)
      assertTrue(matcher.excludes("a/b"), pattern)
    }
  }

  @Test
  fun `a regex metacharacter in a pattern means itself`() {
    // The format holds no metacharacter of a regex, and thus the regex tier escapes each of them. A gap in the escape either takes the
    // regex apart, which logs an error and fails this test, or changes what the pattern matches.
    val matcher = matcherOf("a?.b\$c^d(e)f{g}h|i+j]k*")

    assertTrue(matcher.excludes("aX.b\$c^d(e)f{g}h|i+j]k"))
    assertTrue(matcher.excludes("aX.b\$c^d(e)f{g}h|i+j]k-tail"))
    // The '.' means a dot and not any character.
    assertFalse(matcher.excludes("aXZb\$c^d(e)f{g}h|i+j]k"))
  }

  @Test
  fun `a case-insensitive file system tells no case apart at any tier`() {
    assertTrue(matcherOf("build", caseSensitive = false).excludes("Build"))
    assertTrue(matcherOf("*.log", caseSensitive = false).excludes("a.LOG", isDirectory = false))
    assertTrue(matcherOf("pre*", caseSensitive = false).excludes("PREfix"))
    assertTrue(matcherOf("*mid*", caseSensitive = false).excludes("aMIDb"))
    assertTrue(matcherOf("a?c", caseSensitive = false).excludes("ABC"))
    assertTrue(matcherOf("docs/generated/", caseSensitive = false).excludes("docs/Generated"))
  }

  // -----------------------------------------------------------------------------------------------------------------------------------
  // Helpers
  // -----------------------------------------------------------------------------------------------------------------------------------

  /** The matcher of the index for [lines], as the reader and the index build it: the reader validates first, and the index compiles. */
  private fun matcherOf(vararg lines: String, caseSensitive: Boolean = true): AnalysisIgnoreMatcher =
    AnalysisIgnoreMatcher("file:///base", null, AnalysisIgnorePattern.compileAll(storedSourcesOf(*lines), caseSensitive), caseSensitive)

  /**
   * Answers as the index does: a path is out when it or a directory above it matches.
   * [com.intellij.workspaceModel.core.fileIndex.impl.ExcludedFileSet.ByUnscopedCondition] walks the parents of a file the same way.
   */
  private fun AnalysisIgnoreMatcher.excludes(relativePath: String, isDirectory: Boolean = true): Boolean {
    val segments = relativePath.split('/')
    return segments.indices.any { index ->
      // Every directory above the path itself is a directory, whatever the path itself is.
      isExcluded(segments.subList(0, index + 1).joinToString("/"), isDirectory = isDirectory || index < segments.lastIndex)
    }
  }

  private fun AnalysisIgnoreMatcher.isExcluded(relativePath: String, isDirectory: Boolean): Boolean =
    isExcluded(relativePath, relativePath.substringAfterLast('/'), isDirectory)

  /** The patterns that [lines] hold, as the parser takes them. */
  private fun sourcesOf(vararg lines: String): List<String> = lines.mapNotNull { AnalysisIgnorePattern.patternSource(it) }

  /** The patterns that [text] holds and the line number of each, as `AnalysisIgnoreFileReader` counts them. */
  private fun numberedSourcesOf(text: String): List<Pair<Int, String>> {
    var lineNumber = 0
    return text.lineSequence().mapNotNull { line ->
      lineNumber++
      AnalysisIgnorePattern.patternSource(line)?.let { lineNumber to it }
    }.toList()
  }

  /** The patterns of [lines] that the reader stores: a line that the format leaves out drops out. */
  private fun storedSourcesOf(vararg lines: String): List<String> =
    sourcesOf(*lines).filter { AnalysisIgnorePattern.validate(it) == AnalysisIgnoreValidated.Supported }

  /** The reason that the format refuses [line], or `null` when it holds it. */
  private fun reasonOf(line: String): AnalysisIgnoreUnsupported? =
    AnalysisIgnorePattern.patternSource(line)
      ?.let { AnalysisIgnorePattern.validate(it) as? AnalysisIgnoreValidated.Unsupported }
      ?.reason
}
