package com.intellij.ide.starter.ide

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.cleanUpWindowsDescendantsOnExit
import com.intellij.ide.starter.starterTestContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class IDETestContextDescendantCleanupTest {
  @Test
  fun `cleanUpDescendantsOnExit defaults to false and survives copy`(@TempDir tempDir: Path) {
    val context = starterTestContext(tempDir.resolve("monolith"), "descendant-cleanup")
    assertFalse(context.cleanUpDescendantsOnExit)

    context.cleanUpDescendantsOnExit = true
    val copied = context.copy()
    assertTrue(copied.cleanUpDescendantsOnExit)
  }

  @Test
  fun `cleanUpDescendantsOnExit follows ConfigurationStorage default`(@TempDir tempDir: Path) {
    try {
      ConfigurationStorage.cleanUpWindowsDescendantsOnExit(true)
      val enabledContext = starterTestContext(tempDir.resolve("enabled"), "descendant-cleanup-enabled")
      assertTrue(enabledContext.cleanUpDescendantsOnExit)

      enabledContext.cleanUpDescendantsOnExit = false
      assertFalse(enabledContext.copy().cleanUpDescendantsOnExit)
    }
    finally {
      ConfigurationStorage.instance().resetToDefault()
    }

    val restoredContext = starterTestContext(tempDir.resolve("restored"), "descendant-cleanup-restored")
    assertFalse(restoredContext.cleanUpDescendantsOnExit)
  }

  @Test
  fun `IDERemDevTestContext preserves backend and frontend cleanUpDescendantsOnExit across from and copy`(@TempDir tempDir: Path) {
    val backend = starterTestContext(tempDir.resolve("backend"), "descendant-cleanup-backend").apply {
      cleanUpDescendantsOnExit = true
    }
    val frontend = starterTestContext(tempDir.resolve("frontend"), "descendant-cleanup-frontend", isFrontend = true)

    val remDev = IDERemDevTestContext.from(backend, frontend)
    assertTrue(remDev.cleanUpDescendantsOnExit)
    assertFalse(remDev.frontendIDEContext.cleanUpDescendantsOnExit)

    remDev.cleanUpDescendantsOnExit = false
    remDev.frontendIDEContext.cleanUpDescendantsOnExit = true
    val copied = remDev.copy() as IDERemDevTestContext
    assertFalse(copied.cleanUpDescendantsOnExit)
    assertTrue(copied.frontendIDEContext.cleanUpDescendantsOnExit)
  }
}
