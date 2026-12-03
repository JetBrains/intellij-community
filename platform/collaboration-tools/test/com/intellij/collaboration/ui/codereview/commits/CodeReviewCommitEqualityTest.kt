// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.codereview.commits

import com.intellij.vcs.log.impl.HashImpl
import com.intellij.vcs.log.util.VcsUserUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class CodeReviewCommitEqualityTest {
  @Test
  fun `commits with the same hash are equal`() {
    val first = CodeReviewCommit.create(HashImpl.build(FIRST_HASH), "First subject", fullMessage = "First subject\n\nFirst body",
                                        VcsUserUtil.createUser("First", "first@example.com"), commitTime = 1L)
    val second = CodeReviewCommit.create(HashImpl.build(FIRST_HASH), "Second subject", fullMessage = "Second subject",
                                         VcsUserUtil.createUser("Second", "second@example.com"), commitTime = 2L)

    assertEquals(first, second)
    assertEquals(first.hashCode(), second.hashCode())
  }

  @Test
  fun `commits with different hashes are not equal`() {
    val author = VcsUserUtil.createUser("Author", "author@example.com")
    val first = CodeReviewCommit.create(HashImpl.build(FIRST_HASH), "Subject", fullMessage = "Subject", author, commitTime = 1L)
    val second = CodeReviewCommit.create(HashImpl.build(SECOND_HASH), "Subject", fullMessage = "Subject", author, commitTime = 1L)

    assertNotEquals(first, second)
  }

  private companion object {
    const val FIRST_HASH = "0123456789abcdef0123456789abcdef01234567"
    const val SECOND_HASH = "fedcba9876543210fedcba9876543210fedcba98"
  }
}
