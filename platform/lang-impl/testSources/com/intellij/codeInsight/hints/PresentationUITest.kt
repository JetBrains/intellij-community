// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.hints

import com.intellij.codeInsight.hints.presentation.ContainerInlayPresentation
import com.intellij.codeInsight.hints.presentation.InlayPresentation
import com.intellij.codeInsight.hints.presentation.PresentationFactory
import com.intellij.codeInsight.hints.presentation.SpacePresentation
import com.intellij.codeInsight.hints.presentation.VerticalListInlayPresentation
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.fail
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Point
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

@TestApplication
class PresentationUITest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    var REPLACE_WITH_ACTUAL: Boolean = false
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  val factory: PresentationFactory by lazy { PresentationFactory(myFixture.editor) }

  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
    myFixture.configureByText("test.java", "class A{}")
  }

  fun getPath() : String {
    return PlatformTestUtil.getCommunityPath()
             .replace(File.separatorChar, '/') + "/platform/lang-impl/testData/editor/inlays/ui/"
  }

  @Test
  fun testContainerPresentation() {
    val inner = ContainerInlayPresentation(SpacePresentation(50, 20), null, InlayPresentationFactory.RoundedCorners(10, 10), Color.BLUE)
    val presentation = ContainerInlayPresentation(inner, InlayPresentationFactory.Padding(3, 5, 6, 8), null, Color.RED)

    testPresentationAsExpected(presentation)
  }

  @Test
  fun testVerticalContainerPresentation() {
    val vertical = VerticalListInlayPresentation(listOf(
      ContainerInlayPresentation(SpacePresentation(30, 10), null, null, Color.BLUE),
      ContainerInlayPresentation(SpacePresentation(15, 7), null, null, Color.RED),
      ContainerInlayPresentation(SpacePresentation(19, 12), null, null, Color.GREEN)
    ))
    testPresentationAsExpected(vertical)
  }


  /**
   * Send click to presentation
   * [x] and [y] must be in coordinates of presentation
   */
  private fun emulateClick(presentation: InlayPresentation, x: Int, y: Int) {
    presentation.mouseClicked(MouseEvent(null, 0, 0, 0, x, y, 1, false), Point(x, y))
  }


  private fun testPresentationAsExpected(presentation: InlayPresentation) {
    val width = presentation.width
    val height = presentation.height

    @Suppress("UndesirableClassUsage")
    val actual = BufferedImage(width, height, BufferedImage.TYPE_4BYTE_ABGR)
    val graphics = actual.graphics
    presentation.paint(graphics as Graphics2D, TextAttributes())

    val expectedFilePath = getPath() + "/" + testName + ".png"
    val file = File(expectedFilePath)
    if (!REPLACE_WITH_ACTUAL) {
      assertTrue(file.exists())
    } else {
      if (!file.exists()) {
        writeImage(actual, file)
        fail("No file found, created from actual")
      }
    }
    val expected = ImageIO.read(file)
    val imagesEqual = imagesEqual(actual, expected)
    if (REPLACE_WITH_ACTUAL) {
      writeImage(actual, file)
    }
    assertTrue(imagesEqual, "Images are different")
  }

  private fun writeImage(actual: BufferedImage, file: File) {
    ImageIO.write(actual, "png", file)
  }

  private fun imagesEqual(img1: BufferedImage, img2: BufferedImage): Boolean {
    if (img1.width != img2.width || img1.height != img2.height) return false
    for (x in 0 until img1.width) {
      for (y in 0 until img1.height) {
        if (img1.getRGB(x, y) != img2.getRGB(x, y)) return false
      }
    }
    return true
  }

}