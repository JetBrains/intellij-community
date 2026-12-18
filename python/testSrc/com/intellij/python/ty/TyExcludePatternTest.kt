// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.ty

import com.intellij.idea.TestFor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * For one `src.exclude` pattern that ty cannot parse, it reports a failed project load and drops the setting, or all the
 * client settings in older versions. `TyExcludedRootEnvTest` checks the result with a real server.
 */
@TestFor(classes = [TyLspClientDescriptor::class], issues = ["PY-94146"])
internal class TyExcludePatternTest {
  @Test
  fun `a POSIX path goes out absolute`() {
    assertEquals("/home/me/project/generated", tyExcludePattern("/home/me/project/generated", workingDrive = null))
  }

  @Test
  fun `a character outside a ty glob is escaped`() {
    assertEquals("""/home/me/My\ Projects/\(old\)/c\+\+\~/a\@b""",
                 tyExcludePattern("/home/me/My Projects/(old)/c++~/a@b", workingDrive = null))
  }

  @Test
  fun `a glob character is escaped`() {
    assertEquals("""/p/\[x\]\*\?\{y\}\!""", tyExcludePattern("/p/[x]*?{y}!", workingDrive = null))
  }

  @Test
  fun `a name that starts with two dots does not read as a parent directory`() {
    assertEquals("""/p/\..hidden/a\..b/.venv""", tyExcludePattern("/p/..hidden/a..b/.venv", workingDrive = null))
  }

  @Test
  fun `letters of any script stand for themselves`() {
    assertEquals("/p/环境/\uD840\uDC00", tyExcludePattern("/p/环境/\uD840\uDC00", workingDrive = null))
  }

  @Test
  fun `a POSIX name with a backslash cannot go out`() {
    assertNull(tyExcludePattern("""/p/a\b""", workingDrive = null))
  }

  @Test
  fun `a Windows path goes out relative to the root of the working drive`() {
    assertEquals("./Users/me/project/.venv", tyExcludePattern("""C:\Users\me\project\.venv""", workingDrive = 'c'))
  }

  @Test
  fun `a Windows path keeps the escapes`() {
    assertEquals("""./Users/me/My\ Projects/x""", tyExcludePattern("""C:\Users\me\My Projects\x""", workingDrive = 'c'))
  }

  @Test
  fun `the drive letter matches in either case`() {
    assertEquals("./work/x", tyExcludePattern("""c:\work\x""", workingDrive = 'C'))
  }

  @Test
  fun `a Windows path on another drive cannot go out`() {
    assertNull(tyExcludePattern("""D:\work\x""", workingDrive = 'c'))
  }

  @Test
  fun `a Windows path cannot go out without a working drive`() {
    assertNull(tyExcludePattern("""C:\work\x""", workingDrive = null))
  }

  @Test
  fun `a UNC path cannot go out`() {
    assertNull(tyExcludePattern("""\\server\share\x""", workingDrive = 'c'))
  }
}
