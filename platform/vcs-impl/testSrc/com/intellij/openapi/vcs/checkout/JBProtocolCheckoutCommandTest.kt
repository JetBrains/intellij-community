// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.checkout

import com.intellij.openapi.application.JBProtocolCommand
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import java.net.URLEncoder

@TestApplication
internal class JBProtocolCheckoutCommandTest {
  @Test
  fun `test link with an address that is not remote is refused`() {
    assertCheckoutLinks(
      expectedMessage = VcsBundle.message("jb.protocol.checkout.not.remote"),
      "file://host.invalid/repo.git",
      "FILE://host.invalid/repo.git",
      " file://host.invalid/repo.git",
      "file:////host.invalid/share/repo",
      "file:/repo",
      "//host.invalid/share/repo",
      "\\\\host.invalid\\share\\repo",
      "/repo",
      "../repo",
      "C:/repo",
      "C:\\repo",
      "git clone file://host.invalid/repo.git",
      "ext::helper",
      "bundle://host.invalid/share/repo.hg",
      "bundle:repo+//host.invalid/share/repo.hg",
      "--config=core.sshCommand=helper:repo",
    )
  }

  @Test
  fun `test link with a remote address is accepted`() {
    assertCheckoutLinks(
      expectedMessage = VcsBundle.message("jb.protocol.no.provider", UNKNOWN_VCS),
      "https://example.com/group/repo.git",
      "HTTPS://user@example.com:8443/repo.git",
      "http://localhost:8080/repo.git",
      "ssh://git@example.com:22/group/repo.git",
      "git://example.com/repo.git",
      "svn+ssh://example.com/repo/trunk",
      "git@example.com:group/repo.git",
      "git@server:/srv/repo.git",
      "example.com:group/repo.git",
    )
  }

  /**
   * Opens a checkout link for each address.
   * The links name an unknown VCS, so an accepted address stops at the provider lookup and does not open the clone dialog.
   */
  private fun assertCheckoutLinks(expectedMessage: String, vararg repositories: String) {
    assertAll(repositories.map { repository ->
      Executable {
        val encoded = URLEncoder.encode(repository, Charsets.UTF_8)
        val result = timeoutRunBlocking { JBProtocolCommand.execute("open/checkout/$UNKNOWN_VCS?checkout.repo=$encoded") }
        assertEquals(expectedMessage, result.message, repository)
      }
    })
  }
}

private const val UNKNOWN_VCS = "unknown-vcs"
