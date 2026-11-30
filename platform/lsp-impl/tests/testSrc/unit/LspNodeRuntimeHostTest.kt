// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.unit

import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.lsp.impl.nodeRuntime.LspNodeHost
import com.intellij.platform.lsp.impl.nodeRuntime.LspNodeRuntimeManager
import com.intellij.platform.lsp.impl.nodeRuntime.shellDirectories
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LspNodeRuntimeHostTest {
  @Test
  fun `the host comes from the platform of the environment`() {
    assertEquals(LspNodeHost.LINUX_X86_64, LspNodeHost.of(EelPlatform.Linux(EelPlatform.Arch.X86_64)))
    assertEquals(LspNodeHost.LINUX_ARM64, LspNodeHost.of(EelPlatform.Linux(EelPlatform.Arch.ARM_64)))
    assertEquals(LspNodeHost.MACOS_ARM64, LspNodeHost.of(EelPlatform.Darwin(EelPlatform.Arch.ARM_64)))
    assertEquals(LspNodeHost.MACOS_X86_64, LspNodeHost.of(EelPlatform.Darwin(EelPlatform.Arch.X86_64)))
    assertEquals(LspNodeHost.WINDOWS_X86_64, LspNodeHost.of(EelPlatform.Windows(EelPlatform.Arch.X86_64)))
    assertEquals(LspNodeHost.WINDOWS_ARM64, LspNodeHost.of(EelPlatform.Windows(EelPlatform.Arch.ARM_64)))
  }

  @Test
  fun `a platform without a Node distribution has no host`() {
    assertNull(LspNodeHost.of(EelPlatform.Linux(EelPlatform.Arch.ARM_32)))
    assertNull(LspNodeHost.of(EelPlatform.Linux(EelPlatform.Arch.X86)))
    assertNull(LspNodeHost.of(EelPlatform.FreeBSD(EelPlatform.Arch.X86_64)))
  }

  @Test
  fun `a Linux environment gets the Linux archive on a Windows IDE`() {
    val host = checkNotNull(LspNodeHost.of(EelPlatform.Linux(EelPlatform.Arch.X86_64)))
    assertEquals("node-v${LspNodeRuntimeManager.NODE_VERSION}-linux-x64.tar.gz", LspNodeRuntimeManager.archiveFileName(host))
  }

  @Test
  fun `the shell directories follow the OS family of the environment`() {
    assertEquals(listOf("/usr/bin", "/bin"), shellDirectories(EelOsFamily.Posix, "D:\\Windows"))
    assertEquals(listOf("D:\\Windows\\System32", "D:\\Windows"), shellDirectories(EelOsFamily.Windows, "D:\\Windows"))
    assertEquals(listOf("C:\\Windows\\System32", "C:\\Windows"), shellDirectories(EelOsFamily.Windows, null))
  }
}
