package com.intellij.ide.starter.driver.reused

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.utility
import com.intellij.driver.sdk.ui.components.common.ideFrame
import com.intellij.driver.sdk.ui.components.common.mainToolbar
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.waitForProjectOpen
import com.intellij.ide.starter.testContextCache.CachedProjectConfiguration
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.RepeatedTest
import java.awt.Point
import java.awt.Rectangle
import java.nio.file.Files
import kotlin.time.Duration.Companion.minutes

/**
 * Verifies that each test starts with the mouse pointer in the main toolbar, and not where the previous test left it.
 *
 * The first repetition checks the IDE start, and the second one checks the recovery of the reused IDE.
 */
@ReusedRun
class PointerPlaceBeforeTestTest {
  companion object {
    @ReusedProject
    private val project: CachedProjectConfiguration = cachedProjectConfiguration(Files.createTempDirectory("pointer-place-project"))
  }

  @RepeatedTest(2)
  fun `a test starts with the pointer in the main toolbar`(driver: Driver) {
    driver.waitForProjectOpen(1.minutes)
    driver.ideFrame {
      val toolbar = Rectangle(mainToolbar.component.getLocationOnScreen(), mainToolbar.getBounds().size)
      val start = driver.pointerLocation()
      assertTrue(start in toolbar, "The pointer is at $start, and the main toolbar is at $toolbar")

      // Leave the pointer in the middle of the frame for the next repetition.
      val frame = component.getLocationOnScreen()
      driver.ui.moveMouse(Point(frame.x + component.width / 2, frame.y + component.height / 2))
      val end = driver.pointerLocation()
      assertFalse(end in toolbar, "The pointer did not leave the main toolbar: $end")
    }
  }
}

private fun Driver.pointerLocation(): Point = utility<MouseInfoRef>().getPointerInfo().getLocation()

@Remote("java.awt.MouseInfo")
private interface MouseInfoRef {
  fun getPointerInfo(): PointerInfoRef
}

@Remote("java.awt.PointerInfo")
private interface PointerInfoRef {
  fun getLocation(): Point
}
