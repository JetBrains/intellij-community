// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.dev.frontend.devBuild

import com.intellij.dev.frontend.DevFrontendBundle
import com.intellij.icons.AllIcons
import com.intellij.ide.IdeTooltip
import com.intellij.ide.IdeTooltipManager
import com.intellij.ide.TooltipEvent
import com.intellij.idea.AppMode
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.TextPanel
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.IntelliJSpacingConfiguration
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.RowLayout
import com.intellij.ui.dsl.builder.SpacingConfiguration
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.text.DateFormatUtil
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.PropertyKey
import java.awt.Color
import java.awt.Font
import java.awt.Point
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

private const val ID = "DevBuildInfo"

private val LOG = logger<DevBuildInfoWidgetFactory>()

/**
 * Shows the git branch and the build time of a dev build in the status bar.
 *
 * The widget is available only in a dev build, which every `(dev build)` run configuration starts.
 * The widget logs its errors and throws none to the status bar or to the tooltip manager.
 */
internal class DevBuildInfoWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = ID

  override fun getDisplayName(): String = DevFrontendBundle.message("status.bar.dev.build.widget.name")

  override fun isAvailable(project: Project): Boolean {
    return AppMode.isRunningFromDevBuild() &&
           runCatching { DevBuildInfoService.getInstance().info != null }.getOrLogException(LOG) == true
  }

  override fun createWidget(project: Project): StatusBarWidget = DevBuildInfoWidget(DevBuildInfoService.getInstance().info!!)
}

private class DevBuildInfoWidget(private val info: DevBuildInfo) : CustomStatusBarWidget {
  /**
   * An empty hidden panel if the widget component fails.
   */
  private val widgetComponent: JComponent by lazy {
    runCatching { DevBuildInfoComponent(info) }.getOrLogException(LOG) ?: JPanel().apply { isVisible = false }
  }

  override fun ID(): String = ID

  override fun getComponent(): JComponent = widgetComponent
}

/**
 * Shows `Dev · <branch> · <time>`: the gray `Dev`, the branch and the build time.
 * The tooltip shows the date of the build.
 */
private class DevBuildInfoComponent(info: DevBuildInfo) : SimpleColoredComponent() {
  init {
    isOpaque = false
    // the status bar sets the widget border, which gives all the padding
    ipad = JBInsets.emptyInsets()
    append(DevFrontendBundle.message("status.bar.dev.build.widget.text.dev"), SimpleTextAttributes.GRAYED_ATTRIBUTES)
    append(SEPARATOR, SimpleTextAttributes.GRAYED_ATTRIBUTES)
    append(info.branch)
    append(SEPARATOR, SimpleTextAttributes.GRAYED_ATTRIBUTES)
    append(DateFormatUtil.formatTime(info.buildTimeMillis))
    // the getter creates the context. The protected field `accessibleContext` is null until the first call
    getAccessibleContext().accessibleDescription = createAccessibleDescription(info)
    IdeTooltipManager.getInstance().setCustomTooltip(this, DevBuildInfoTooltip(this, info))
  }

  override fun getFont(): Font = TextPanel.getFont()

  override fun getForeground(): Color = JBUI.CurrentTheme.StatusBar.Widget.FOREGROUND
}

private const val SEPARATOR: @NlsSafe String = " · "

/**
 * The text of the tooltip for a screen reader, because the tooltip shows only on a mouse hover.
 */
private fun createAccessibleDescription(info: DevBuildInfo): @NlsSafe String {
  return listOfNotNull(
    DevFrontendBundle.message("status.bar.dev.build.widget.tooltip.branch") + " " + info.branch,
    info.commit?.let { DevFrontendBundle.message("status.bar.dev.build.widget.tooltip.commit") + " " + it.take(10) },
    DevFrontendBundle.message("status.bar.dev.build.widget.tooltip.built") + " " + DateFormatUtil.formatDateTime(info.buildTimeMillis),
    DevFrontendBundle.message("status.bar.dev.build.widget.tooltip.checkout") + " " + FileUtil.getLocationRelativeToUserHome(info.checkout.toString()),
  ).joinToString(", ")
}

/**
 * The tooltip shows the branch, the commit, the build time and the checkout. Each row has an icon.
 * If an IDE started the dev build, the checkout row has a link that opens the checkout in that IDE.
 *
 * The tooltip makes its content at each show, because the service gets the commit subject and the parent IDE after the start.
 * The tooltip stays when the mouse goes from the widget to the tooltip, so that the user can click the link.
 */
private class DevBuildInfoTooltip(component: JComponent, private val info: DevBuildInfo) : IdeTooltip(component, Point(), JPanel(), component) {
  init {
    setHint(true)
    setToCenter(true)
    setPreferredPosition(Balloon.Position.above)
  }

  override fun beforeShow(): Boolean {
    val content = runCatching { createTooltipContent(info, DevBuildInfoService.getInstance(), ::hide) }.getOrLogException(LOG)
                  ?: return false
    setTipComponent(content)
    return true
  }

  override fun canAutohideOn(event: TooltipEvent): Boolean = !event.isIsEventInsideBalloon

  override fun canBeDismissedOnTimeout(): Boolean = false
}

/**
 * The rows of the tooltip have smaller vertical gaps than the rows of a dialog.
 */
private val TOOLTIP_SPACING: SpacingConfiguration = object : IntelliJSpacingConfiguration() {
  override val verticalComponentGap: Int = 2
}

private val TOOLTIP_LABEL_FOREGROUND: Color = JBColor.namedColor("ToolTip.infoForeground", JBUI.CurrentTheme.ContextHelp.FOREGROUND)

private val TOOLTIP_LINK_FOREGROUND: Color = JBColor.namedColor("ToolTip.linkForeground", JBUI.CurrentTheme.Link.Foreground.ENABLED)

/**
 * The values are in a monospaced font, except the build time. The commit row shows the subject under the hash.
 */
private fun createTooltipContent(info: DevBuildInfo, service: DevBuildInfoService, hideTooltip: () -> Unit): JComponent {
  @NlsSafe val checkout = FileUtil.getLocationRelativeToUserHome(info.checkout.toString())
  val commitSubject = service.commitSubject
  val hasParentIde = service.parentIde != null
  val content = panel {
    customizeSpacingConfiguration(TOOLTIP_SPACING) {
      row {
        label(DevFrontendBundle.message("status.bar.dev.build.widget.tooltip.title")).bold().applyToComponent {
          foreground = UIUtil.getToolTipForeground()
        }
      }
      infoRow(AllIcons.Vcs.Branch, "status.bar.dev.build.widget.tooltip.branch") {
        monospacedValue(info.branch)
      }
      info.commit?.let { commit ->
        infoRow(AllIcons.Vcs.CommitNode, "status.bar.dev.build.widget.tooltip.commit") {
          monospacedValue(commit.take(10))
        }
        commitSubject?.let { commitSubjectRow(it) }
      }
      infoRow(AllIcons.Vcs.History, "status.bar.dev.build.widget.tooltip.built") {
        value(DateFormatUtil.formatDateTime(info.buildTimeMillis))
      }
      infoRow(AllIcons.Nodes.Folder, "status.bar.dev.build.widget.tooltip.checkout") {
        monospacedValue(checkout)
        if (hasParentIde) {
          link(DevFrontendBundle.message("status.bar.dev.build.widget.tooltip.open.in.parent.ide")) {
            hideTooltip()
            service.openInParentIde()
          }.applyToComponent { foreground = TOOLTIP_LINK_FOREGROUND }
        }
      }
    }
  }
  content.isOpaque = false
  return content
}

private fun Panel.infoRow(icon: Icon, labelKey: @PropertyKey(resourceBundle = "messages.DevFrontendBundle") String, value: Row.() -> Unit) {
  row {
    icon(tooltipIcon(icon)).gap(RightGap.SMALL)
    label(DevFrontendBundle.message(labelKey)).applyToComponent { foreground = TOOLTIP_LABEL_FOREGROUND }
    value()
  }.layout(RowLayout.PARENT_GRID)
}

/**
 * The dark variant of [icon] if the tooltip background is dark. The tooltip of a light theme can have a dark background.
 */
private fun tooltipIcon(icon: Icon): Icon {
  return if (ColorUtil.isDark(JBUI.CurrentTheme.Tooltip.background())) IconLoader.getDarkIcon(icon, true) else icon
}

/**
 * The subject is in the value column, under the hash.
 * All rows use the grid of the panel, so that the icons, the labels and the values are in columns.
 */
private fun Panel.commitSubjectRow(subject: @NlsSafe String) {
  row {
    cell()
    cell()
    // the text is HTML, so the subject is escaped
    @NlsSafe val html = StringUtil.escapeXmlEntities(subject)
    text(html, maxLineLength = 50).applyToComponent {
      foreground = UIUtil.getToolTipForeground()
      font = monospacedFont(font)
      // the text sets the wrap width from the font again
      text = html
    }
  }.layout(RowLayout.PARENT_GRID).topGap(TopGap.NONE)
}

private fun Row.value(text: @NlsSafe String): Cell<JLabel> {
  return label(text).applyToComponent { foreground = UIUtil.getToolTipForeground() }
}

private fun Row.monospacedValue(text: @NlsSafe String): Cell<JLabel> {
  return value(text).applyToComponent { font = monospacedFont(font) }
}

/**
 * The editor font, with the size of [font].
 */
private fun monospacedFont(font: Font): Font {
  return EditorFontType.getGlobalPlainFont().deriveFont(font.size2D)
}
