// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.UnifiedPluginBundleItem
import com.intellij.ide.plugins.marketplace.PluginNameAndId
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.newui.canUninstallAsBundleMember
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Placeholder
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.concurrency.annotations.RequiresEdt
import javax.swing.JCheckBox
import javax.swing.JComponent

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class PluginBundleUninstallDialog @RequiresEdt constructor(
  parent: JComponent,
  private val bundle: UnifiedPluginBundleItem,
  private val installed: Map<PluginId, PluginUiModel>,
  private val dependents: Map<PluginId, List<PluginNameAndId>>,
) : DialogWrapper(parent, true) {
  private val choices = LinkedHashMap<PluginId, JCheckBox>()
  private lateinit var dependencyWarning: Placeholder

  val selectedPlugins: Set<PluginId>
    get() = choices.filterValues { it.isSelected }.keys

  init {
    title = IdeBundle.message("plugin.bundles.uninstall.title", bundle.name)
    setOKButtonText(IdeBundle.message("plugin.bundles.uninstall.action"))
    init()
  }

  override fun createCenterPanel(): JComponent {
    val included = bundle.included.mapNotNull(installed::get)
    val recommended = bundle.recommended.mapNotNull(installed::get)
    if (included.isEmpty() && recommended.isEmpty()) {
      return panel { row { text(IdeBundle.message("plugin.bundles.uninstall.no.members")) } }
    }
    val plugins = panel {
      row { dependencyWarning = placeholder().resizableColumn().align(AlignX.FILL) }
      if (included.isNotEmpty()) {
        row { label(IdeBundle.message("plugin.bundles.uninstall.included")).bold() }
        memberRows(included, selectedByDefault = true)
      }
      if (recommended.isNotEmpty()) {
        row { label(IdeBundle.message("plugin.bundles.details.recommended")).bold() }
          .topGap(if (included.isEmpty()) TopGap.NONE else TopGap.SMALL)
        memberRows(recommended, selectedByDefault = false)
      }
    }
    updateDependencyWarning()
    val scrollPane = bundleReviewScrollPane(plugins).apply { fitBundleReviewList() }
    return panel {
      val messageKey = if (choices.isEmpty()) "plugin.bundles.uninstall.no.removable.members" else "plugin.bundles.uninstall.instructions"
      row { text(IdeBundle.message(messageKey)).resizableColumn() }.bottomGap(BottomGap.SMALL)
      row { cell(scrollPane).resizableColumn().align(Align.FILL) }.resizableRow()
    }
  }

  private fun Panel.memberRows(plugins: List<PluginUiModel>, selectedByDefault: Boolean) {
    for (plugin in plugins) {
      val id = plugin.pluginId
      val name = JBLabel(plugin.name ?: id.idString)
      val details = bundleReviewSecondaryLabel(bundleReviewPluginDetails(plugin.vendor, plugin.version))
      if (plugin.canUninstallAsBundleMember()) {
        bundleReviewPluginRow(plugin.getDescriptor(), name, details, trailing = null) {
          isSelected = selectedByDefault
          choices[id] = this
          addItemListener { updateDependencyWarning() }
        }
      }
      else {
        val status = when {
          plugin.isDeleted -> "plugin.bundles.uninstall.pending"
          plugin.isBundled || plugin.isBundledUpdate -> "plugin.bundles.uninstall.member.bundled"
          else -> "plugin.bundles.uninstall.member.required"
        }
        bundleReviewPluginRow(plugin.getDescriptor(), name, details, bundleReviewSecondaryLabel(IdeBundle.message(status)))
      }
    }
  }

  private fun updateDependencyWarning() {
    val selected = selectedPlugins
    val affected = selected.asSequence().flatMap { dependents[it].orEmpty() }
      .filter { it.id !in selected }.distinctBy { it.id }.toList()
    dependencyWarning.component = if (affected.isEmpty()) null else panel {
      val names = affected.joinToString(", ") { StringUtil.escapeXmlEntities(it.name) }
      val warning = bundleReviewBanner(IdeBundle.message("plugin.bundles.uninstall.dependents", names), warning = true)
      row { cell(warning).resizableColumn().align(AlignX.FILL) }.bottomGap(BottomGap.SMALL)
    }
  }

  override fun getPreferredFocusedComponent(): JComponent? = choices.values.firstOrNull()
}
