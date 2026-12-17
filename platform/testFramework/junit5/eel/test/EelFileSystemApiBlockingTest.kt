// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.junit5.eel

import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.provider.utils.EelFileSystemApiBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.io.path.name

@TestApplication
internal class EelFileSystemApiBlockingTest {
  @Test
  fun `a temporary file of the local Eel API has the prefix and the suffix`() {
    val file = EelFileSystemApiBlocking.createTemporaryFile(localEel, "eel-blocking-", ".txt", true)
    try {
      assertTrue(Files.isRegularFile(file), "$file")
      assertTrue(file.name.startsWith("eel-blocking-"), file.name)
      assertTrue(file.name.endsWith(".txt"), file.name)
    }
    finally {
      Files.deleteIfExists(file)
    }
  }
}
