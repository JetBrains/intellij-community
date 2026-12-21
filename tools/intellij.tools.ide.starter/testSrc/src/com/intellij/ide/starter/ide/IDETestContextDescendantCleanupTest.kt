package com.intellij.ide.starter.ide

import com.intellij.ide.starter.starterTestContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class IDETestContextDescendantCleanupTest {
  @Test
  fun `cleanUpDescendantsOnExit defaults to true and survives copy`(@TempDir tempDir: Path) {
    val context = starterTestContext(tempDir.resolve("monolith"), "descendant-cleanup")
    assertTrue(context.cleanUpDescendantsOnExit)

    context.cleanUpDescendantsOnExit = false
    val copied = context.copy()
    assertFalse(copied.cleanUpDescendantsOnExit)
  }

  @Test
  fun `IDERemDevTestContext preserves backend and frontend cleanUpDescendantsOnExit across from and copy`(@TempDir tempDir: Path) {
    val backend = starterTestContext(tempDir.resolve("backend"), "descendant-cleanup-backend").apply {
      cleanUpDescendantsOnExit = false
    }
    val frontend = starterTestContext(tempDir.resolve("frontend"), "descendant-cleanup-frontend", isFrontend = true)

    val remDev = IDERemDevTestContext.from(backend, frontend)
    assertFalse(remDev.cleanUpDescendantsOnExit)
    assertTrue(remDev.frontendIDEContext.cleanUpDescendantsOnExit)

    remDev.frontendIDEContext.cleanUpDescendantsOnExit = false
    val copied = remDev.copy() as IDERemDevTestContext
    assertFalse(copied.cleanUpDescendantsOnExit)
    assertFalse(copied.frontendIDEContext.cleanUpDescendantsOnExit)
  }
}
