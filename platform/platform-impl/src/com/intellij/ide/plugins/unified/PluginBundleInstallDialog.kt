// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginBundleDependencyStatus
import com.intellij.ide.plugins.PluginBundleEntryStatus
import com.intellij.ide.plugins.PluginBundleInstallEntry
import com.intellij.ide.plugins.PluginBundleInstallPreview
import com.intellij.ide.plugins.PluginBundleInstallSelection
import com.intellij.ide.plugins.PluginDependencyAnalysis.DependencyRef
import com.intellij.ide.plugins.PluginNode
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.updateSettings.impl.shortenPluginSourceNameForLabel
import com.intellij.openapi.updateSettings.impl.shortenPluginSourceNameForPopup
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.components.DropDownLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.BottomGap
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Placeholder
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.PropertyKey
import java.awt.event.ItemEvent
import java.net.URI
import javax.swing.JCheckBox
import javax.swing.JComponent

internal class PluginBundleInstallDialog @RequiresEdt constructor(
  parent: JComponent,
  private val bundleName: String,
  private val bundleRepositoryUrl: String?,
  private val preview: PluginBundleInstallPreview.Ready,
  defaultPlan: PluginBundleInstallSelection,
  private val scope: CoroutineScope,
  private val resolvePlan: suspend (Map<PluginId, String?>) -> PluginBundleInstallSelection,
) : DialogWrapper(parent, true) {
  private val controls = LinkedHashMap<PluginId, Choice>()
  private val hasInstalledIncluded = preview.entries.any { it.status == PluginBundleEntryStatus.INSTALLED } || preview.toEnable.isNotEmpty()
  private var reviewedSelection = preview.defaultSelection
  private var reviewedPlan = defaultPlan
  private var resolution: Job? = null
  private lateinit var reviewSummary: Placeholder
  private lateinit var dependencyReview: Placeholder

  var confirmedPlan: PluginBundleInstallSelection? = null
    private set

  init {
    title = IdeBundle.message("plugin.bundles.install.title", bundleName)
    setOKButtonText(IdeBundle.message("plugin.bundles.install.action"))
    init()
    isOKActionEnabled = canInstall()
  }

  private val selection: Map<PluginId, String?>
    get() = buildMap {
      for ((id, choice) in controls) {
        if (choice.checkbox.isSelected) put(id, (choice.source?.selectedItem ?: choice.defaultSource).url)
      }
    }

  override fun createCenterPanel(): JComponent {
    val plugins = panel {
      for (entry in preview.entries) {
        installPluginRow(entry)
      }
      row { dependencyReview = placeholder().resizableColumn().align(AlignX.FILL) }
    }
    val scrollPane = bundleReviewScrollPane(plugins)
    val content = panel {
      row { reviewSummary = placeholder().resizableColumn().align(AlignX.FILL) }.bottomGap(BottomGap.SMALL)
      row { cell(scrollPane).resizableColumn().align(Align.FILL) }.resizableRow()
    }
    showReview(reviewedPlan)
    scrollPane.fitBundleReviewList()
    return content
  }

  private fun Panel.installPluginRow(entry: PluginBundleInstallEntry) {
    val candidate = entry.candidates.firstOrNull()
    val name = JBLabel(entry.installed?.name ?: candidate?.name ?: entry.id.idString)
    val details = bundleReviewSecondaryLabel(bundleReviewPluginDetails(
      entry.installed?.vendor ?: candidate?.vendor, entry.installed?.version ?: candidate?.version,
    )).apply { isVisible = text.isNotEmpty() }
    val iconDescriptor = entry.installed ?: candidate?.getDescriptor() ?: PluginNode(entry.id)
    if (candidate == null) {
      val statusKey: @PropertyKey(resourceBundle = IdeBundle.BUNDLE) String =
        if (preview.enables(entry)) "plugin.bundles.member.enable"
        else entryStatusKey(entry.status)
      bundleReviewPluginRow(iconDescriptor, name, details, bundleReviewSecondaryLabel(IdeBundle.message(statusKey)))
      return
    }

    val picker = if (entry.candidates.size > 1) createSourcePicker(entry.candidates) { model ->
      name.text = model.name ?: entry.id.idString
      details.text = bundleReviewPluginDetails(model.vendor, model.version)
      details.isVisible = details.text.isNotEmpty()
      selectionChanged()
    }
    else null
    bundleReviewPluginRow(iconDescriptor, name, details, sourcePresentation(candidate.repositoryName, picker)) {
      isSelected = true
      controls[entry.id] = Choice(this, SourceOption(candidate.repositoryName), picker)
      addItemListener { selectionChanged() }
    }
  }

  private fun createSourcePicker(candidates: List<PluginUiModel>, changed: (PluginUiModel) -> Unit): DropDownLink<SourceOption> {
    val models = candidates.associateBy { SourceOption(it.repositoryName) }
    val sources = models.keys.toList()
    val labels = sources.associateWith { sourceDisplayName(it.url) }
    val labelCounts = labels.values.groupingBy { it }.eachCount()
    val displayNames = labels.mapValues { (source, label) ->
      if (labelCounts.getValue(label) == 1) label else shortenPluginSourceNameForLabel(sourceName(source.url))
    }
    return object : DropDownLink<SourceOption>(sources.first(), { link ->
      JBPopupFactory.getInstance().createPopupChooserBuilder(sources)
        .setAccessibleName(sourceFieldLabel(link.selectedItem.url))
        .setSelectedValue(link.selectedItem, true)
        .setNamerForFiltering { sourceName(it.url) }
        .setRenderer(listCellRenderer { text(shortenPluginSourceNameForPopup(sourceName(value.url))) })
        .setItemChosenCallback { link.selectedItem = it }
        .createPopup()
    }) {
      override fun itemToString(item: SourceOption): String = sourceDisplayName(item.url)
    }.apply {
      putClientProperty("html.disable", true)
      updateSourcePresentation(displayNames.getValue(selectedItem))
      addItemListener { event ->
        if (event.stateChange == ItemEvent.SELECTED) {
          updateSourcePresentation(displayNames.getValue(selectedItem))
          changed(models.getValue(selectedItem))
        }
      }
    }
  }

  private fun DropDownLink<SourceOption>.updateSourcePresentation(@Nls displayName: String) {
    val name = sourceName(selectedItem.url)
    text = displayName
    toolTipText = name
    accessibleContext.accessibleName = name
    accessibleContext.accessibleDescription = sourceFieldLabel(selectedItem.url)
  }

  private fun sourceFieldLabel(repositoryUrl: String?): @Nls String =
    if (repositoryUrl == bundleRepositoryUrl) IdeBundle.message("plugin.bundles.install.source.label")
    else IdeBundle.message("plugin.bundles.install.alternative.source.label")

  private fun sourcePresentation(repositoryUrl: String?, picker: DropDownLink<SourceOption>? = null): JComponent = panel {
    val value = picker ?: JBLabel(sourceDisplayName(repositoryUrl)).apply {
      putClientProperty("html.disable", true)
      toolTipText = sourceName(repositoryUrl)
      accessibleContext.accessibleName = toolTipText
      accessibleContext.accessibleDescription = sourceFieldLabel(repositoryUrl)
    }
    customizeSpacingConfiguration(bundleReviewRowSpacing) {
      row { cell(value).align(AlignX.RIGHT) }
      row { cell(bundleReviewSecondaryLabel(sourceFieldLabel(repositoryUrl))).align(AlignX.RIGHT) }
    }
  }

  override fun getPreferredFocusedComponent(): JComponent? = controls.values.firstOrNull()?.checkbox

  private fun canInstall(): Boolean = hasInstalledIncluded || controls.values.any { it.checkbox.isSelected }

  private fun selectionChanged() {
    resolution?.cancel()
    setErrorText(null)
    val current = selection
    if (current == reviewedSelection) {
      showReview(reviewedPlan)
      isOKActionEnabled = canInstall()
      return
    }

    showReview(null)
    isOKActionEnabled = false
    if (!canInstall()) return
    dependencyReview.component = JBLabel(IdeBundle.message("plugin.bundles.install.checking.dependencies"))
    resolution = scope.launch(Dispatchers.EDT + ModalityState.current().asContextElement()) {
      try {
        val plan = resolvePlan(current)
        ensureActive()
        reviewedSelection = current
        reviewedPlan = plan
        showReview(plan)
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        ensureActive()
        LOG.info("Cannot resolve plugin bundle selection", e)
        dependencyReview.component = null
        setErrorText(IdeBundle.message("plugin.bundles.install.prepare.failed", bundleName))
      }
      isOKActionEnabled = canInstall()
    }
  }

  private fun showReview(plan: PluginBundleInstallSelection?) {
    val messages = buildList<@Nls String> {
      if (selection.values.any { it != bundleRepositoryUrl } || plan?.additional?.any { it.plugin.repositoryName != bundleRepositoryUrl } == true) {
        add(IdeBundle.message("plugin.bundles.install.review.alternative.sources"))
      }
      val skipped = preview.entries.any { entry ->
        when (entry.status) {
          PluginBundleEntryStatus.DISABLED -> !preview.enables(entry)
          PluginBundleEntryStatus.UNAVAILABLE -> true
          PluginBundleEntryStatus.INSTALLED, PluginBundleEntryStatus.AVAILABLE -> false
        }
      }
      if (skipped) {
        add(IdeBundle.message("plugin.bundles.install.review.skipped"))
      }
      if (plan?.problems?.isNotEmpty() == true) {
        add(IdeBundle.message("plugin.bundles.install.review.requirements"))
      }
      if (isNotEmpty() && !canInstall()) {
        add(IdeBundle.message("plugin.bundles.install.instructions"))
      }
    }
    reviewSummary.component = when {
      preview.entries.isEmpty() -> panel { row { text(IdeBundle.message("plugin.bundles.details.empty")) } }
      !hasInstalledIncluded && controls.isEmpty() -> panel { row { text(IdeBundle.message("plugin.bundles.install.no.eligible.entries")) } }
      messages.isEmpty() -> panel { row { text(IdeBundle.message("plugin.bundles.install.instructions")) } }
      else -> bundleReviewBanner(
        messages.joinToString("<br>") { StringUtil.escapeXmlEntities(it) },
        warning = plan?.problems?.isNotEmpty() == true,
      )
    }
    dependencyReview.component = plan?.takeIf { it.additional.isNotEmpty() || it.problems.isNotEmpty() }?.let { reviewed ->
      panel {
        row { label(IdeBundle.message("plugin.bundles.install.dependencies.title")).bold() }.topGap(TopGap.SMALL)
        for (dependency in reviewed.additional) {
          val model = dependency.plugin
          val details = bundleReviewSecondaryLabel(bundleReviewPluginDetails(model.vendor, model.version))
          val name = JBLabel(model.name ?: model.pluginId.idString)
          bundleReviewPluginRow(model.getDescriptor(), name, details, sourcePresentation(model.repositoryName))
        }
        val plugins = (reviewed.selected + reviewed.additional.map { it.plugin }).associateBy { it.pluginId }
        for (problem in reviewed.problems) {
          val id = when (val dependency = problem.dependency) {
            is DependencyRef.Plugin -> dependency.pluginId.idString
            is DependencyRef.ContentModule -> dependency.moduleId.displayName
          }
          val requiredBy = plugins[problem.requiredBy]?.name ?: problem.requiredBy.idString
          val messageKey = when (problem.status) {
            PluginBundleDependencyStatus.DISABLED -> "plugin.bundles.install.dependency.disabled"
            PluginBundleDependencyStatus.UNAVAILABLE -> "plugin.bundles.install.dependency.unavailable"
          }
          row { comment(IdeBundle.message(messageKey, StringUtil.escapeXmlEntities(requiredBy), StringUtil.escapeXmlEntities(id))) }
        }
      }
    }
  }

  override fun doOKAction() {
    if (!isOKActionEnabled) return
    if (reviewedSelection != selection) {
      selectionChanged()
      return
    }
    confirmedPlan = reviewedPlan
    super.doOKAction()
  }

  override fun dispose() {
    resolution?.cancel()
    super.dispose()
  }

  private data class Choice(
    val checkbox: JCheckBox,
    val defaultSource: SourceOption,
    val source: DropDownLink<SourceOption>?,
  )

  internal data class SourceOption(val url: String?)
}

private fun entryStatusKey(status: PluginBundleEntryStatus): @PropertyKey(resourceBundle = IdeBundle.BUNDLE) String = when (status) {
  PluginBundleEntryStatus.INSTALLED -> "plugin.bundles.member.installed"
  PluginBundleEntryStatus.DISABLED -> "plugin.bundles.member.disabled"
  PluginBundleEntryStatus.UNAVAILABLE -> "plugin.bundles.member.unavailable"
  PluginBundleEntryStatus.AVAILABLE -> error("Available bundle entry has no controls")
}

private fun sourceName(repositoryUrl: String?): @Nls String =
  repositoryUrl ?: IdeBundle.message("plugin.update.source.presentable.name.marketplace")

private fun sourceDisplayName(repositoryUrl: String?): @Nls String {
  if (repositoryUrl == null) return sourceName(null)
  val uri = try {
    URI.create(repositoryUrl)
  }
  catch (_: IllegalArgumentException) {
    null
  }
  val host = uri?.host?.let { if (uri.port < 0) it else "$it:${uri.port}" }
  return shortenPluginSourceNameForLabel(host ?: repositoryUrl)
}

private val LOG = logger<PluginBundleInstallDialog>()
