// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.vcs

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TerminalCommitHashShapeTest {
  private fun hashes(line: String): List<String> = TerminalCommitHashShape.find(line).map { line.substring(it) }

  @Test
  fun `finds short and full hashes`() {
    val full = "5b0248fa65f2f" + "0".repeat(27)
    assertThat(hashes("5b0248fa65f2f IJPL-261090 make it public, see $full")).containsExactly("5b0248fa65f2f", full)
  }

  @Test
  fun `finds a SHA-256 hash`() {
    val sha256 = "ab12".repeat(16)
    assertThat(hashes("commit $sha256")).containsExactly(sha256)
  }

  @Test
  fun `finds hashes in git output forms`() {
    assertThat(hashes("commit ee0fded (HEAD -> master)")).containsExactly("ee0fded")
    assertThat(hashes("[master ee0fded] subject")).containsExactly("ee0fded")
    assertThat(hashes("see `ee0fded`.")).containsExactly("ee0fded")
    assertThat(hashes("ee0fded..d298f22")).containsExactly("ee0fded", "d298f22")
  }

  @Test
  fun `rejects digit-only words and wrong lengths`() {
    assertThat(hashes("20261119 1234567")).isEmpty()
    assertThat(hashes("abc123")).isEmpty()
    assertThat(hashes("a1".repeat(33))).isEmpty()
  }

  @Test
  fun `rejects letter-only words`() {
    assertThat(hashes("deadbeef defaced facade0 0facade")).containsExactly("facade0", "0facade")
  }

  @Test
  fun `rejects hex inside a longer token`() {
    assertThat(hashes("0x1f2e3d4c")).isEmpty()
    assertThat(hashes("/tmp/abcdef12/file")).isEmpty()
    assertThat(hashes("https://example.com/commit/abcdef12")).isEmpty()
    assertThat(hashes("123e4567-e89b-12d3-a456-426614174000")).isEmpty()
    assertThat(hashes("#dead1eef")).isEmpty()
    assertThat(hashes("abcdef12.txt")).isEmpty()
    assertThat(hashes("cafe1abe_1")).isEmpty()
    assertThat(hashes("java.lang.Object@5e2de80c")).isEmpty()
  }

  @Test
  fun `treats letters and digits of any script as word characters`() {
    assertThat(hashes("файл.abcdef12")).isEmpty()
    assertThat(hashes("abcdef12.файл")).isEmpty()
    assertThat(hashes("коммитabcdef12")).isEmpty()
    assertThat(hashes("abcdef12коммит")).isEmpty()
    assertThat(hashes("коммит abcdef12.")).containsExactly("abcdef12")
  }

  @Test
  fun `stops after the hash limit`() {
    val line = (1..TerminalCommitHashShape.MAX_HASHES_PER_LINE + 5).joinToString(" ") { "abcdef%04d".format(it) }
    val found = hashes(line)
    assertThat(found).hasSize(TerminalCommitHashShape.MAX_HASHES_PER_LINE)
    assertThat(found.first()).isEqualTo("abcdef0001")
  }

  @Test
  fun `finds a hash at the end of a long line`() {
    val line = "x".repeat(1_000_000) + " ee0fded " + "0123456789abcdef".repeat(100_000)
    assertThat(hashes(line)).containsExactly("ee0fded")
  }
}
