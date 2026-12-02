// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.ide.IdeBundle
import com.intellij.openapi.application.productMigration.plainTextArea
import com.intellij.openapi.application.productMigration.plainTextButton
import com.intellij.openapi.application.productMigration.plainTextLink
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import javax.accessibility.AccessibleRole
import javax.swing.plaf.basic.BasicHTML

class MigrationUiTest {
  @Test
  fun `texts are shown as plain text`() {
    val source = "<html><b>A</b> < B & C"

    val area = plainTextArea(source, JBFont.label(), width = 300)
    assertEquals(source, area.text)
    assertEquals(AccessibleRole.LABEL, area.accessibleContext.accessibleRole)

    val button = plainTextButton(source) {}
    assertEquals(source, button.text)
    assertNull(button.getClientProperty(BasicHTML.propertyKey))

    val link = plainTextLink(source) {}
    assertEquals(source, link.text)
    assertNull(link.getClientProperty(BasicHTML.propertyKey))
  }

  @Test
  fun `notification action text is plain text`() {
    val generic = IdeBundle.message("update.toolbar.widget.restart.text")
    assertEquals(generic, migrationReadyActionText(null))
    assertEquals(generic, migrationReadyActionText(MigrationReadyTexts("Ready", "<html><b>Restart</b>")))
    assertEquals(generic, migrationReadyActionText(MigrationReadyTexts("Ready", "<HTML>Restart")))
    assertEquals("Restart to Update", migrationReadyActionText(MigrationReadyTexts("Ready", "Restart to Update")))
    assertEquals("Save && Restart __now", migrationReadyActionText(MigrationReadyTexts("Ready", "Save & Restart _now")))
  }

  @Test
  fun `a benefit with no icon starts its text at the x of a benefit with an icon`() {
    for (hasDetail in listOf(true, false)) {
      val withIcon = migrationBenefitLead(EmptyIcon.create(16), hasDetail)
      val withDot = migrationBenefitLead(null, hasDetail)
      assertEquals(withIcon.preferredSize.width, withDot.preferredSize.width, "a benefit ${if (hasDetail) "with" else "without"} a second line")
    }
  }

  @Test
  fun `a benefit with one line starts its text at the x of a benefit with two lines`() {
    val icon = EmptyIcon.create(16)
    assertEquals(migrationBenefitLead(icon, hasDetail = true).preferredSize.width, migrationBenefitLead(icon, hasDetail = false).preferredSize.width)
  }

  @Test
  fun `the dot of a benefit with no icon is centered on the place of an icon`() {
    val dot = migrationBenefitLead(null, hasDetail = true)
    dot.size = dot.preferredSize
    val image = BufferedImage(dot.width, dot.height, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    dot.paint(g)
    g.dispose()
    val painted = (0 until image.width).filter { x -> (0 until image.height).any { y -> image.getRGB(x, y) ushr 24 != 0 } }
    assertTrue(painted.isNotEmpty(), "the dot is painted")
    // the icon of a benefit is 16 points wide and starts at the left edge of its column
    assertEquals(JBUI.scale(8).toDouble(), (painted.first() + painted.last()) / 2.0, 1.5)
  }
}
