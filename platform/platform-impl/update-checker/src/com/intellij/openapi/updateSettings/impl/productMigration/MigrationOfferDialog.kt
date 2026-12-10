// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.ui.laf.darcula.ui.DarculaButtonUI
import com.intellij.openapi.application.productMigration.MigrationBackground
import com.intellij.openapi.application.productMigration.MIGRATION_PARAGRAPH_LINE_HEIGHT
import com.intellij.openapi.application.productMigration.MigrationImageData
import com.intellij.openapi.application.productMigration.migrationLogoIcon
import com.intellij.openapi.application.productMigration.plainTextArea
import com.intellij.openapi.application.productMigration.plainTextButton
import com.intellij.openapi.application.productMigration.plainTextLink
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.updateSettings.impl.IdeUpdateWidgetState
import com.intellij.ui.JBColor
import com.intellij.ui.PopupBorder
import com.intellij.ui.WindowRoundedCornersManager
import com.intellij.ui.WindowMoveListener
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.AlignY
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.dsl.gridLayout.UnscaledGapsY
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import javax.swing.Action
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Graphics
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.SwingConstants
import javax.swing.border.Border

// The sizes follow the Figma mockup "Dialog - GoLand moves to Unified IDE": a 500 wide dialog with 32 side insets.
private const val LOGO_SIZE = 48
/** The gap in points between the title of a benefit and its gray second line. */
private const val BENEFIT_DETAIL_GAP = 4
private const val BENEFIT_ICON_SIZE = 16

/** The icon sits 3 pt lower than the top of the text, so it lines up with the first line. */
private const val ICON_TOP_OFFSET = 3
private const val SIDE_INSET = 32
private const val TOP_INSET = 24
private const val ARROW_GAP = 12
private const val TITLE_TOP_GAP = 13
private const val BODY_TOP_GAP = 8
private const val BENEFITS_TOP_GAP = 12
private const val BENEFIT_GAP = 12
private const val BULLET_GAP = 12
private const val LINK_TOP_GAP = 12
private const val LINK_BOTTOM_GAP = 12

/** The width of the column with the bullet. The text of a bullet wraps inside the column next to it, so its lines align. */
private const val BULLET_COLUMN_WIDTH = 28

/** The icon offset of a benefit without a second line: the icon sits on the middle of the line. */
private const val SINGLE_LINE_ICON_TOP_OFFSET = 1

/** The column of a dot in the list of plain bullets: the dot is about 5 pt wide, and the text starts 10 pt after it. */
private const val DOT_COLUMN_WIDTH = 15

/** The dot is drawn this many points higher than the text baseline. */
private const val DOT_RAISE = 1

/**
 * The start of a benefit row: its icon, or a dot when the benefit has no icon.
 * All rows take the same column, so the text of each row starts at the same x.
 * The icon of a benefit with one line sits higher, on the middle of the line.
 * The dot is centered on the place of an icon.
 */
@ApiStatus.Internal
fun migrationBenefitLead(icon: Icon?, hasDetail: Boolean): JComponent {
  val columnWidth = BULLET_COLUMN_WIDTH
  if (icon == null) {
    return dot(columnWidth, centerX = BENEFIT_ICON_SIZE / 2)
  }
  val iconOffset = if (hasDetail) ICON_TOP_OFFSET else SINGLE_LINE_ICON_TOP_OFFSET
  return JBLabel(LoweredIcon(icon, JBUI.scale(iconOffset))).apply {
    horizontalAlignment = SwingConstants.LEFT
    verticalAlignment = SwingConstants.TOP
    preferredSize = Dimension(JBUI.scale(columnWidth), JBUI.scale(BENEFIT_ICON_SIZE + iconOffset))
  }
}

/**
 * The dot of a bullet in a column of [columnWidth] points, in the secondary text color, drawn 1 pt higher than the baseline of the text next to it.
 * The dot is centered on [centerX] points, or starts at the left edge when it is `null`.
 */
private fun dot(columnWidth: Int = DOT_COLUMN_WIDTH, centerX: Int? = null): JComponent {
  val font = JBFont.label()
  val reference = plainTextArea("•", font, JBUI.scale(DOT_COLUMN_WIDTH))
  return object : JComponent() {
    init {
      isOpaque = false
      preferredSize = Dimension(JBUI.scale(columnWidth), reference.preferredSize.height)
    }

    override fun paintComponent(g: Graphics) {
      g.font = font
      g.color = UIUtil.getContextHelpForeground()
      GraphicsUtil.setupAAPainting(g)
      val x = centerX?.let { JBUI.scale(it) - g.fontMetrics.stringWidth("•") / 2 } ?: 0
      g.drawString("•", x, g.fontMetrics.ascent - JBUI.scale(DOT_RAISE))
    }
  }
}

/**
 * The offer of the migration to another product. The server gives all texts and images. The client defines the actions.
 */
internal class MigrationOfferDialog(
  private val project: Project?,
  private val content: MigrationOfferContent,
) : DialogWrapper(project) {
  private val offer = content.offer
  private val primaryButton = plainTextButton(offer.primaryButton) {
    MigrationUsageCollector.offerAccepted(project)
    close(OK_EXIT_CODE)
    startMigrationUpdate(project, content)
  }
  private val secondaryButton = plainTextButton(offer.secondaryButton) { doCancelAction() }

  init {
    title = offer.title
    // the mockup has no window title bar: the dialog is a card that the person can still move by its content
    setUndecorated(true)
    init()
    // like LicenseExpirationDialog: a popup border and the rounded corners of the window
    rootPane.windowDecorationStyle = JRootPane.NONE
    rootPane.border = PopupBorder.Factory.create(true, true)
    contentPane.background = UIUtil.getPanelBackground()
    WindowRoundedCornersManager.configure(this)
    window.accessibleContext.accessibleDescription = offer.body
  }

  /** By the button guidelines the focused button is the second most popular one, and the default button is the primary one. */
  override fun getPreferredFocusedComponent(): JComponent = secondaryButton

  /** No border around the content: the background picture reaches the edge of the window. */
  override fun createContentPaneBorder(): Border = JBUI.Borders.empty()

  override fun createActions(): Array<Action> = emptyArray()

  override fun createCenterPanel(): JComponent {
    val contentWidth = JBUI.scale(offer.width - 2 * SIDE_INSET)
    val logoSize = JBUI.scale(LOGO_SIZE)
    val body = panel {
      row {
        icon(svgIcon(content.sourceLogo, logoSize, logoSize)).customize(UnscaledGaps.EMPTY)
        icon(AllIcons.Actions.Forward).customize(UnscaledGaps(left = ARROW_GAP, right = ARROW_GAP))
        icon(svgIcon(content.targetLogo, logoSize, logoSize)).customize(UnscaledGaps.EMPTY)
      }
      row { cell(plainTextArea(offer.title, JBFont.h1().asBold(), contentWidth)) }.customize(UnscaledGapsY(top = TITLE_TOP_GAP))
      row { cell(plainTextArea(offer.body, JBFont.label(), contentWidth, MIGRATION_PARAGRAPH_LINE_HEIGHT)) }.customize(UnscaledGapsY(top = BODY_TOP_GAP))
      if (offer.benefits.isNotEmpty()) {
        // an icon, a title and a second line; a benefit with no icon shows a bullet in the same column
        for ((index, benefit) in offer.benefits.withIndex()) {
          val icon = content.benefitIcons.getOrNull(index)?.let { svgIcon(it, JBUI.scale(BENEFIT_ICON_SIZE), JBUI.scale(BENEFIT_ICON_SIZE)) }
                     ?: benefit.platformIcon?.let { IconLoader.findIcon(it, AllIcons::class.java.classLoader) }
          row {
            val lead = migrationBenefitLead(icon, hasDetail = benefit.detail != null)
            cell(lead).align(AlignY.TOP).customize(UnscaledGaps.EMPTY)
            cell(benefitText(benefit, contentWidth - lead.preferredSize.width)).customize(UnscaledGaps.EMPTY)
          }.customize(UnscaledGapsY(top = if (index == 0) BENEFITS_TOP_GAP else BENEFIT_GAP))
        }
      }
      else {
        for ((index, bullet) in offer.bullets.withIndex()) {
          row {
            cell(dot()).align(AlignY.TOP).customize(UnscaledGaps.EMPTY)
            cell(plainTextArea(bullet, JBFont.label(), contentWidth - JBUI.scale(DOT_COLUMN_WIDTH), MIGRATION_PARAGRAPH_LINE_HEIGHT)).customize(UnscaledGaps.EMPTY)
          }.customize(UnscaledGapsY(top = if (index == 0) BENEFITS_TOP_GAP else BULLET_GAP))
        }
      }
      offer.learnMore?.let { link ->
        row {
          cell(plainTextLink(link.text) {
            MigrationUsageCollector.offerLinkClicked(project)
            BrowserUtil.browse(link.url, project)
          })
        }
          .customize(UnscaledGapsY(top = LINK_TOP_GAP, bottom = LINK_BOTTOM_GAP))
      }
    }
    body.isOpaque = false
    // the panels of the layout must not paint over the background picture that is drawn under them
    makePanelsTransparent(body)
    body.border = JBUI.Borders.empty(TOP_INSET, SIDE_INSET, 0, SIDE_INSET)
    // The background is not a row: it is drawn under the content, at the top right corner, and the text goes over it.
    val background = content.background?.let { MigrationBackground(it) { !JBColor.isBright() } }
    return object : JPanel(BorderLayout()) {
      override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        background?.paint(this, g, width, height)
      }
    }.apply {
      add(body, BorderLayout.CENTER)
      WindowMoveListener(this).installTo(this)
    }
  }

  /** The title of a benefit and, under it, its second line in the gray text color. */
  private fun benefitText(benefit: MigrationBenefit, textWidth: Int): JComponent {
    val result = JPanel()
    result.layout = BoxLayout(result, BoxLayout.Y_AXIS)
    result.isOpaque = false
    result.add(plainTextArea(benefit.title, JBFont.label(), textWidth, MIGRATION_PARAGRAPH_LINE_HEIGHT).apply { alignmentX = 0f })
    benefit.detail?.let { detail ->
      result.add(Box.createVerticalStrut(JBUI.scale(BENEFIT_DETAIL_GAP)))
      result.add(plainTextArea(detail, JBFont.label(), textWidth, MIGRATION_PARAGRAPH_LINE_HEIGHT).apply {
        foreground = UIUtil.getContextHelpForeground()
        alignmentX = 0f
      })
    }
    return result
  }

  override fun createSouthPanel(): JComponent {
    primaryButton.putClientProperty(DarculaButtonUI.DEFAULT_STYLE_KEY, true)
    rootPane.defaultButton = primaryButton
    return panel {
      row {
        cell(secondaryButton).align(AlignX.RIGHT).resizableColumn()
        cell(primaryButton)
      }
    }.apply { border = JBUI.Borders.empty(8, SIDE_INSET, 16, SIDE_INSET) }
  }

  /** "Remind Me Later", Esc and the close button. */
  override fun doCancelAction() {
    MigrationUsageCollector.offerPostponed(project)
    IdeUpdateWidgetState.getInstance().remindMeLater()
    super.doCancelAction()
  }

  private fun svgIcon(image: MigrationImageData, maxWidth: Int, maxHeight: Int): Icon =
    migrationLogoIcon(image, maxWidth, maxHeight) { !JBColor.isBright() }
}

/** An icon drawn [offset] lower than its own top, so it lines up with the first line of the text next to it. */
private class LoweredIcon(private val icon: Icon, private val offset: Int) : Icon {
  override fun paintIcon(c: java.awt.Component?, g: Graphics, x: Int, y: Int) = icon.paintIcon(c, g, x, y + offset)
  override fun getIconWidth(): Int = icon.iconWidth
  override fun getIconHeight(): Int = icon.iconHeight + offset
}

private fun makePanelsTransparent(component: java.awt.Component) {
  if (component is JPanel && component.isOpaque) {
    component.isOpaque = false
  }
  if (component is java.awt.Container) {
    component.components.forEach(::makePanelsTransparent)
  }
}
