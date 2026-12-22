// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.marketplace.DependencyType
import com.intellij.ide.plugins.marketplace.ModuleDependency
import com.intellij.ide.plugins.marketplace.PluginContentModule
import com.intellij.ide.plugins.marketplace.PluginModule
import com.intellij.ide.plugins.marketplace.PluginNameAndId
import com.intellij.ide.plugins.newui.PluginNodeModelBuilderFactory
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.unified.PluginBundleInstallDialog
import com.intellij.ide.plugins.unified.PluginBundleUninstallDialog
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.BuildNumber
import com.intellij.platform.pluginSystem.testFramework.PluginSetTestBuilder
import com.intellij.platform.testFramework.plugins.depends
import com.intellij.platform.testFramework.plugins.installAt
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.platform.testFramework.plugins.pluginAlias
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.ClickListener
import com.intellij.ui.components.DropDownLink
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JCheckBox
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlin.io.path.writeText
import kotlin.math.abs

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@TestApplication
internal class PluginBundleInstallPlannerTest {
  @TempDir
  lateinit var directory: Path

  private val build = BuildNumber.fromString("271.100")!!
  private val registry get() = PluginBundleRegistry(directory)

  @Test
  fun `reports installed bundles before reading repositories`() {
    val installed = bundle()
    assertThat(registry.registerIfAbsent(installed)).isTrue()
    val sources = TestSources()
    val planner = planner(sources)

    assertThat(planner.preview(installed.descriptor)).isEqualTo(PluginBundleInstallPreview.AlreadyInstalled(installed.descriptor))
    val newer = installed.descriptor.copy(version = "2.0")
    assertThat(planner.preview(newer)).isEqualTo(PluginBundleInstallPreview.AlreadyInstalled(installed.descriptor))
    val incompatible = bundle(bundleId = "ruby").descriptor.copy(buildRange = PluginBundleBuildRange.parse("272", null))
    assertThat(planner.preview(incompatible)).isEqualTo(PluginBundleInstallPreview.IncompatibleBuild)
    assertThat(sources.requests).isEmpty()
  }

  @Test
  fun `uninstall defaults to removable included plugins and warns about dependents`(): Unit = timeoutRunBlocking {
    val included = model("included", null)
    val recommended = model("recommended", null)
    val bundled = object : PluginUiModel by model("bundled", null) {
      override val isBundled: Boolean = true
    }
    val installed = listOf(included, recommended, bundled).associateBy { it.pluginId }
    val item = UnifiedPluginBundleItem(descriptor = bundle(
      included = listOf(included.pluginId.idString, bundled.pluginId.idString, "absent.included"),
      recommended = listOf(recommended.pluginId.idString, "absent.recommended"),
    ).descriptor)
    val dependents = mapOf(included.pluginId to listOf(PluginNameAndId(checkNotNull(recommended.name), recommended.pluginId)))

    withContext(Dispatchers.EDT) {
      val dialog = PluginBundleUninstallDialog(JPanel(), item, installed, dependents)
      try {
        val firstChoice = dialog.preferredFocusedComponent as JCheckBox
        val scrollPane = checkNotNull(UIUtil.getParentOfType(JScrollPane::class.java, firstChoice))
        val rows = scrollPane.viewport.view
        rows.size = rows.preferredSize
        UIUtil.layoutRecursively(rows)
        val checkboxes = UIUtil.uiTraverser(rows).filter(JCheckBox::class.java).toList()
        assertThat(checkboxes.map { it.accessibleContext.accessibleName }).containsExactly(included.name, recommended.name)
        val labels = UIUtil.uiTraverser(rows).filter(JLabel::class.java).toList()
        assertThat(labels.map { it.text }).contains(included.name, recommended.name, bundled.name)
          .doesNotContain("absent.included", "absent.recommended")
        val icons = labels.filter { it.parent === rows && it.icon != null }.map { it.bounds }
        val choices = checkboxes.map { SwingUtilities.convertRectangle(it.parent, it.bounds, rows) }
        assertThat(icons).hasSize(3)
        assertThat(icons.map { it.x }.distinct()).hasSize(1)
        assertThat(choices[0].x).isEqualTo(choices[1].x)
        for ((choice, icon) in choices.zip(listOf(icons.first(), icons.last()))) {
          assertThat(choice.maxX).isLessThan(icon.minX)
          assertThat(abs(choice.centerY - icon.centerY)).isLessThanOrEqualTo(1.0)
        }
        assertThat(dialog.selectedPlugins).containsExactly(included.pluginId)
        val warning = IdeBundle.message("plugin.bundles.uninstall.dependents", recommended.name)
        fun reviewText(): List<String> = UIUtil.uiTraverser(scrollPane).filter(JEditorPane::class.java)
          .map { it.document.getText(0, it.document.length).trim() }.toList()

        assertThat(reviewText()).contains(warning)
        val recommendedLabel = labels.single { it.labelFor === checkboxes[1] }
        recommendedLabel.dispatchEvent(ClickListener.SyntheticClickEvent(
          recommendedLabel, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1,
        ))
        assertThat(dialog.selectedPlugins).containsExactly(included.pluginId, recommended.pluginId)
        assertThat(reviewText()).doesNotContain(warning)

        checkboxes.forEach { it.isSelected = false }
        assertThat(dialog.selectedPlugins).isEmpty()
        assertThat(dialog.isOKActionEnabled).isTrue()
      }
      finally {
        dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
      }
    }
  }

  @Test
  fun `shows inventory and selects missing included plugins from eligible sources`() {
    val inventory = inventory("installed", "disabled", disabled = listOf("disabled"))
    val preferred = model("primary", BUNDLE_REPOSITORY)
    val fallback = model("fallback", null)
    val alternate = model("fallback", OTHER_REPOSITORY)
    val recommended = model("recommended", BUNDLE_REPOSITORY)
    val sources = TestSources(preferred, model("primary", null), fallback, alternate, recommended)
    val planner = planner(sources, inventory)
    val descriptor = bundle(
      included = listOf("installed", "disabled", "primary", "fallback", "missing"),
      recommended = listOf("recommended"),
    ).descriptor

    val preview = planner.preview(descriptor) as PluginBundleInstallPreview.Ready
    assertThat(preview.entries.map { it.status }).containsExactly(
      PluginBundleEntryStatus.INSTALLED, PluginBundleEntryStatus.DISABLED, PluginBundleEntryStatus.AVAILABLE,
      PluginBundleEntryStatus.AVAILABLE, PluginBundleEntryStatus.UNAVAILABLE, PluginBundleEntryStatus.AVAILABLE,
    )
    assertThat(preview.entries[2].candidates).containsExactly(preferred)
    assertThat(preview.entries[3].candidates).containsExactly(fallback, alternate)
    assertThat(preview.defaultSelection)
      .containsExactlyEntriesOf(linkedMapOf(id("primary") to BUNDLE_REPOSITORY, id("fallback") to null))
    assertThat(sources.requests.first().second)
      .containsExactlyInAnyOrder(id("primary"), id("fallback"), id("missing"), id("recommended"))
    assertThat(sources.requests.drop(1).flatMap { it.second }).doesNotContain(id("primary"), id("recommended"))

    val selection = preview.defaultSelection + (id("fallback") to OTHER_REPOSITORY) + (id("recommended") to BUNDLE_REPOSITORY)
    assertThat(planner.resolveSelection(preview, selection).selected).containsExactly(preferred, alternate, recommended)
    assertThat(registry.list()).isEmpty()
  }

  @Test
  fun `allows direct install when the bundle source can supply the plan`() {
    val root = model("root", BUNDLE_REPOSITORY, "helper")
    val helper = model("helper", BUNDLE_REPOSITORY)
    val sources = TestSources(root, helper, model("recommended", BUNDLE_REPOSITORY))
    val planner = planner(sources, inventory("installed", disabled = emptyList()))
    val descriptor = bundle(included = listOf("installed", "root"), recommended = listOf("recommended")).descriptor

    val preview = planner.preview(descriptor, includeRecommended = false) as PluginBundleInstallPreview.Ready
    val plan = planner.resolveSelection(preview, preview.defaultSelection)

    assertThat(sources.requests).containsExactly(BUNDLE_REPOSITORY to setOf(root.pluginId), BUNDLE_REPOSITORY to setOf(helper.pluginId))
    assertThat(plan.selected).containsExactly(root)
    assertThat(plan.additional.single().plugin).isSameAs(helper)
    assertThat(plan.pluginsInInstallOrder()).containsExactly(helper, root)
    assertThat(preview.canInstallFromBundleSource(BUNDLE_REPOSITORY, plan)).isTrue()
  }

  @Test
  fun `a suggestion plans a bundle with an installed record and enables disabled included plugins`() {
    val installed = bundle(included = listOf("disabled", "root"))
    assertThat(registry.registerIfAbsent(installed)).isTrue()
    val root = model("root", BUNDLE_REPOSITORY)
    val planner = planner(TestSources(root), inventory("disabled", disabled = listOf("disabled")))

    val preview = planner.preview(installed.descriptor, includeRecommended = false, suggestion = true) as PluginBundleInstallPreview.Ready
    val plan = planner.resolveSelection(preview, preview.defaultSelection)

    assertThat(preview.toEnable.map { it.pluginId }).containsExactly(id("disabled"))
    assertThat(plan.selected).containsExactly(root)
    assertThat(preview.canInstallFromBundleSource(BUNDLE_REPOSITORY, plan)).isTrue()
    val pageView = planner.preview(bundle(bundleId = "other", included = listOf("disabled")).descriptor) as PluginBundleInstallPreview.Ready
    assertThat(pageView.toEnable).isEmpty()
  }

  @Test
  fun `a suggestion does not enable an included plugin that the user did not disable`() {
    val installed = bundle(included = listOf("broken"))
    assertThat(registry.registerIfAbsent(installed)).isTrue()
    // The plugin is installed and it does not load. The predicate reports no disable of the user, as for an absent
    // required dependency.
    val plugins = inventory("broken", disabled = listOf("broken"))
    val unresolved = PluginBundleInstallPlanner(registry, plugins, build, BUNDLE_REPOSITORY, TestSources()) { false }

    val preview = unresolved.preview(installed.descriptor, includeRecommended = false, suggestion = true)
                  as PluginBundleInstallPreview.Ready
    val entry = preview.entries.single()

    assertThat(entry.status).isEqualTo(PluginBundleEntryStatus.DISABLED)
    assertThat(entry.userDisabled).isFalse()
    assertThat(preview.toEnable).isEmpty()
    // The review dialog must open, so the user reads that the install skips the plugin.
    val plan = unresolved.resolveSelection(preview, preview.defaultSelection)
    assertThat(preview.canInstallFromBundleSource(BUNDLE_REPOSITORY, plan)).isFalse()
  }

  @Test
  fun `a suggestion counts on the plugins that it enables`() {
    val plugins = Files.createDirectory(directory.resolve("installed-plugins"))
    plugin("core") { name = "core" }.installAt(plugins)
    plugin("dependent") {
      name = "dependent"
      depends("core")
    }.installAt(plugins)
    plugin("broken") {
      name = "broken"
      depends("core")
      depends("absent")
    }.installAt(plugins)
    val inventory = PluginSetTestBuilder.fromPath(plugins).withDisabledPlugins("core").build(configureClassLoaders = false)
    val root = model("root", BUNDLE_REPOSITORY, "core")
    val planner = planner(TestSources(root), inventory)

    val preview = planner.preview(bundle(included = listOf("core", "dependent", "root")).descriptor, includeRecommended = false,
                                  suggestion = true) as PluginBundleInstallPreview.Ready
    val plan = planner.resolveSelection(preview, preview.defaultSelection)

    assertThat(preview.toEnable.map { it.pluginId }).containsExactly(id("core"))
    assertThat(preview.entries.single { it.id == id("dependent") }.loadsAfterEnable).isTrue()
    assertThat(plan.problems).isEmpty()
    assertThat(preview.canInstallFromBundleSource(BUNDLE_REPOSITORY, plan)).isTrue()

    // The plugin also requires an absent plugin, so the enable does not make it load.
    val broken = planner.preview(bundle(included = listOf("core", "broken")).descriptor, includeRecommended = false,
                                 suggestion = true) as PluginBundleInstallPreview.Ready
    assertThat(broken.entries.single { it.id == id("broken") }.loadsAfterEnable).isFalse()
    assertThat(broken.canInstallFromBundleSource(BUNDLE_REPOSITORY, planner.resolveSelection(broken, broken.defaultSelection))).isFalse()

    // The Plugins page enables no plugin, so the disabled dependency stays a problem.
    val pageView = planner.preview(bundle(included = listOf("root")).descriptor, includeRecommended = false) as PluginBundleInstallPreview.Ready
    assertThat(planner.resolveSelection(pageView, pageView.defaultSelection).problems.map { it.status })
      .containsExactly(PluginBundleDependencyStatus.DISABLED)
  }

  @Test
  fun `requires review when the bundle source cannot supply the plan`() {
    val sources = TestSources(
      model("fallback", null),
      model("needs-fallback", BUNDLE_REPOSITORY, "fallback"),
      model("needs-missing", BUNDLE_REPOSITORY, "missing"),
    )
    val planner = planner(sources, inventory("disabled", disabled = listOf("disabled")))

    for (entry in listOf("fallback", "needs-fallback", "needs-missing", "missing", "disabled")) {
      val preview = planner.preview(bundle(included = listOf(entry)).descriptor) as PluginBundleInstallPreview.Ready
      val plan = planner.resolveSelection(preview, preview.defaultSelection)
      assertThat(preview.canInstallFromBundleSource(BUNDLE_REPOSITORY, plan)).describedAs(entry).isFalse()
    }
  }

  @Test
  fun `shows plugin rows and switches fallback sources by full URL`(): Unit = timeoutRunBlocking {
    val url = "https://example.com/repository/download/installers/1234567890:id/product-plugins/plugins.xml"
    val fallback = model("fallback", url)
    val alternative = model("fallback", OTHER_REPOSITORY).apply {
      name = "Fallback from another source"
    }
    val dependency = model("helper", OTHER_REPOSITORY)
    val preview = PluginBundleInstallPreview.Ready(
      listOf(
        PluginBundleInstallEntry(fallback.pluginId, true, PluginBundleEntryStatus.AVAILABLE, null, listOf(fallback, alternative)),
        PluginBundleInstallEntry(id("missing"), true, PluginBundleEntryStatus.UNAVAILABLE, null, emptyList()),
      ),
    )
    val plan = PluginBundleInstallSelection(listOf(fallback), emptyList(), emptyList())
    val alternativePlan = PluginBundleInstallSelection(
      listOf(alternative),
      listOf(PluginBundleDependencyInstall(dependency, fallback.pluginId)),
      listOf(PluginBundleDependencyProblem(
        fallback.pluginId, PluginDependencyAnalysis.DependencyRef.of(id("disabled")), PluginBundleDependencyStatus.DISABLED,
      )),
    )
    val scope = this

    withContext(Dispatchers.EDT) {
      val selections = mutableListOf<Map<PluginId, String?>>()
      val dialog = PluginBundleInstallDialog(JPanel(), "Go", BUNDLE_REPOSITORY, preview, plan, scope) { selection ->
        selections.add(selection)
        alternativePlan
      }
      try {
        val checkbox = dialog.preferredFocusedComponent as JCheckBox
        val scrollPane = checkNotNull(UIUtil.getParentOfType(JScrollPane::class.java, checkbox))
        val components = UIUtil.uiTraverser(scrollPane)
        val content = checkNotNull(UIUtil.getParentOfType(DialogPanel::class.java, scrollPane))
        fun reviewText(): String = UIUtil.uiTraverser(content).filter(JEditorPane::class.java)
          .map { it.document.getText(0, it.document.length).trim() }.toList().joinToString("\n")
        @Suppress("UNCHECKED_CAST")
        val source = components.filter(DropDownLink::class.java).toList().single() as DropDownLink<PluginBundleInstallDialog.SourceOption>
        val pluginName = components.filter(JLabel::class.java).toList().single { it.labelFor === checkbox }
        assertThat(pluginName.text).isEqualTo(fallback.name)
        assertThat(checkbox.accessibleContext.accessibleName).isEqualTo(fallback.name)
        assertThat(checkbox.isSelected).isTrue()
        assertThat(components.filter(JLabel::class.java).any { it.icon != null }).isTrue()
        assertThat(source.text).isEqualTo("example.com")
        assertThat(source.toolTipText).isEqualTo(url)
        assertThat(source.accessibleContext.accessibleName).isEqualTo(url)
        val alternativeSourceLabel = IdeBundle.message("plugin.bundles.install.alternative.source.label")
        assertThat(components.filter(JLabel::class.java).map { it.text }.toList()).contains(alternativeSourceLabel)
        assertThat(source.accessibleContext.accessibleDescription).isEqualTo(alternativeSourceLabel)
        assertThat(reviewText()).contains(
          IdeBundle.message("plugin.bundles.install.review.alternative.sources"),
          IdeBundle.message("plugin.bundles.install.review.skipped"),
        )

        source.selectedItem = PluginBundleInstallDialog.SourceOption(OTHER_REPOSITORY)
        assertThat(pluginName.text).isEqualTo(alternative.name)
        assertThat(checkbox.accessibleContext.accessibleName).isEqualTo(alternative.name)
        assertThat(source.text).isEqualTo("other.example.com")
        assertThat(source.toolTipText).isEqualTo(OTHER_REPOSITORY)
        assertThat(dialog.isOKActionEnabled).isFalse()
        waitUntilAssertSucceeds { assertThat(dialog.isOKActionEnabled).isTrue() }
        assertThat(selections).containsExactly(mapOf(fallback.pluginId to OTHER_REPOSITORY))
        assertThat(components.filter(JLabel::class.java).any { it.text == dependency.name }).isTrue()
        assertThat(components.filter(JLabel::class.java).toList().count { it.text == alternativeSourceLabel }).isEqualTo(2)
        assertThat(reviewText()).contains(
          IdeBundle.message("plugin.bundles.install.review.requirements"),
          IdeBundle.message("plugin.bundles.install.dependency.disabled", alternative.name, "disabled"),
        )
        dialog.performOKAction()
        assertThat(dialog.confirmedPlan).isSameAs(alternativePlan)
      }
      finally {
        dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
      }
    }
  }

  @Test
  fun `resolves selected dependencies and lists additional installs once`() {
    val root = model("root", BUNDLE_REPOSITORY, "toolkit").apply {
      addDependency(id("optional"), true)
      mainModuleDependencies = listOf(ModuleDependency(type = DependencyType.MODULE, moduleName = "runtime.module"))
    }
    val toolkit = model("toolkit", BUNDLE_REPOSITORY).apply {
      contentModules = listOf(PluginContentModule("toolkit.core", "required"), PluginContentModule("toolkit.optional", "optional"))
      modules = listOf(
        PluginModule("toolkit.core", listOf(ModuleDependency(type = DependencyType.PLUGIN, pluginId = "helper"))),
        PluginModule("toolkit.optional", listOf(ModuleDependency(type = DependencyType.PLUGIN, pluginId = "ignored"))),
      )
    }
    val runtime = model("runtime", null).apply {
      contentModules = listOf(PluginContentModule("runtime.module", "required"))
    }
    val helper = model("helper", OTHER_REPOSITORY, "root", "toolkit")
    val sources = TestSources(root, toolkit, runtime, helper, model("optional", BUNDLE_REPOSITORY), model("ignored", BUNDLE_REPOSITORY))
    sources.moduleOwners["runtime.module"] = runtime.pluginId
    val planner = planner(sources)
    val preview = planner.preview(
      bundle(included = listOf("root"), recommended = listOf("toolkit")).descriptor,
    ) as PluginBundleInstallPreview.Ready

    val plan = planner.resolveSelection(preview, preview.defaultSelection)

    assertThat(plan.selected).containsExactly(root)
    assertThat(plan.additional).containsExactly(
      PluginBundleDependencyInstall(toolkit, root.pluginId),
      PluginBundleDependencyInstall(runtime, root.pluginId),
      PluginBundleDependencyInstall(helper, toolkit.pluginId),
    )
    assertThat(plan.problems).isEmpty()
    assertThat(registry.list()).isEmpty()
  }

  @Test
  fun `reports unavailable and disabled dependencies and rejects invalid selections`() {
    val inventory = inventory("installed", "disabled", disabled = listOf("disabled"))
    val root = model("root", BUNDLE_REPOSITORY, "installed", "disabled", "missing")
    val planner = planner(TestSources(root), inventory)
    val preview = planner.preview(bundle(included = listOf("root", "unavailable")).descriptor) as PluginBundleInstallPreview.Ready

    val plan = planner.resolveSelection(preview, preview.defaultSelection)
    assertThat(plan.additional).isEmpty()
    assertThat(plan.problems.map { it.status })
      .containsExactly(PluginBundleDependencyStatus.DISABLED, PluginBundleDependencyStatus.UNAVAILABLE)
    assertThat(plan.problems.map { it.dependency }).containsExactly(
      PluginDependencyAnalysis.DependencyRef.of(id("disabled")), PluginDependencyAnalysis.DependencyRef.of(id("missing")),
    )
    assertThatThrownBy { planner.resolveSelection(preview, mapOf(id("root") to OTHER_REPOSITORY)) }
      .isInstanceOf(IllegalArgumentException::class.java)
    assertThatThrownBy { planner.resolveSelection(preview, mapOf(id("unavailable") to null)) }
      .isInstanceOf(IllegalArgumentException::class.java)
    assertThatThrownBy { planner.resolveSelection(preview, mapOf(id("unknown") to null)) }
      .isInstanceOf(IllegalArgumentException::class.java)
  }

  @Test
  fun `resolves depends entries through installed plugin aliases`() {
    val plugins = Files.createDirectory(directory.resolve("installed-plugins"))
    plugin("runtime") { pluginAlias("example.runtime") }.installAt(plugins)
    plugin("disabled-runtime") { pluginAlias("example.disabled") }.installAt(plugins)
    val inventory = PluginSetTestBuilder.fromPath(plugins).withDisabledPlugins("disabled-runtime")
      .build(configureClassLoaders = false)
    val root = model("root", BUNDLE_REPOSITORY, "example.runtime", "example.disabled")
    val sources = TestSources(root)
    val planner = planner(sources, inventory)
    val preview = planner.preview(bundle(included = listOf("root")).descriptor) as PluginBundleInstallPreview.Ready

    val plan = planner.resolveSelection(preview, preview.defaultSelection)

    assertThat(plan.additional).isEmpty()
    assertThat(plan.problems).containsExactly(
      PluginBundleDependencyProblem(
        root.pluginId, PluginDependencyAnalysis.DependencyRef.of(id("example.disabled")), PluginBundleDependencyStatus.DISABLED,
      ),
    )
    assertThat(sources.requests).containsExactly(BUNDLE_REPOSITORY to setOf(root.pluginId))
  }

  @Test
  fun `requires a plugin ID for a depends entry that matches a content module name`() {
    val root = model("root", BUNDLE_REPOSITORY, "runtime.module")
    val runtime = model("runtime", BUNDLE_REPOSITORY).apply {
      contentModules = listOf(PluginContentModule("runtime.module", "required"))
    }
    val sources = TestSources(root, runtime)
    sources.moduleOwners["runtime.module"] = runtime.pluginId
    val planner = planner(sources)
    val preview = planner.preview(bundle(included = listOf("root"), recommended = listOf("runtime")).descriptor)
      as PluginBundleInstallPreview.Ready
    val problem = PluginBundleDependencyProblem(
      root.pluginId, PluginDependencyAnalysis.DependencyRef.of(id("runtime.module")), PluginBundleDependencyStatus.UNAVAILABLE,
    )

    val plan = planner.resolveSelection(preview, preview.defaultSelection)
    assertThat(plan.additional).isEmpty()
    assertThat(plan.problems).containsExactly(problem)

    val planWithSelectedRuntime = planner.resolveSelection(preview, preview.defaultSelection + (runtime.pluginId to BUNDLE_REPOSITORY))
    assertThat(planWithSelectedRuntime.problems).containsExactly(problem)
  }

  @Test
  fun `uses the module published by the planned plugin version`() {
    val root = model("root", BUNDLE_REPOSITORY).apply {
      mainModuleDependencies = listOf(ModuleDependency(type = DependencyType.MODULE, moduleName = "runtime.module"))
    }
    val customRuntime = model("runtime", BUNDLE_REPOSITORY)
    val marketplaceRuntime = model("runtime", null).apply {
      contentModules = listOf(PluginContentModule("runtime.module", "required"))
    }
    val sources = TestSources(root, customRuntime, marketplaceRuntime)
    sources.moduleOwners["runtime.module"] = marketplaceRuntime.pluginId
    val planner = planner(sources)
    val preview = planner.preview(bundle(included = listOf("root", "runtime")).descriptor) as PluginBundleInstallPreview.Ready

    val planWithSelectedRuntime = planner.resolveSelection(preview, preview.defaultSelection)
    assertThat(planWithSelectedRuntime.additional).isEmpty()
    assertThat(planWithSelectedRuntime.problems.single().status).isEqualTo(PluginBundleDependencyStatus.UNAVAILABLE)

    val planWithoutSelectedRuntime = planner.resolveSelection(preview, mapOf(root.pluginId to BUNDLE_REPOSITORY))
    assertThat(planWithoutSelectedRuntime.additional).containsExactly(PluginBundleDependencyInstall(marketplaceRuntime, root.pluginId))
    assertThat(planWithoutSelectedRuntime.problems).isEmpty()
  }

  @Test
  fun `recognizes a module provided by a later dependency`() {
    val root = model("root", BUNDLE_REPOSITORY).apply {
      mainModuleDependencies = listOf(
        ModuleDependency(type = DependencyType.MODULE, moduleName = "runtime.module"),
        ModuleDependency(type = DependencyType.PLUGIN, pluginId = "runtime"),
      )
    }
    val runtime = model("runtime", BUNDLE_REPOSITORY).apply {
      contentModules = listOf(PluginContentModule("runtime.module", "required"))
    }
    val planner = planner(TestSources(root, runtime))
    val preview = planner.preview(bundle(included = listOf("root")).descriptor) as PluginBundleInstallPreview.Ready

    val plan = planner.resolveSelection(preview, preview.defaultSelection)

    assertThat(plan.additional).containsExactly(PluginBundleDependencyInstall(runtime, root.pluginId))
    assertThat(plan.problems).isEmpty()
  }

  @Test
  fun `loads candidates and dependencies from a configured custom repository`() {
    val repository = directory.resolve("repo.xml")
    repository.writeText("""
      <plugin-repository>
        <idea-plugin>
          <id>root</id><name>Root</name><version>1.0</version><download-url>root.zip</download-url><depends>helper</depends>
        </idea-plugin>
        <idea-plugin>
          <id>helper</id><name>Helper</name><version>1.0</version><download-url>helper.zip</download-url>
        </idea-plugin>
      </plugin-repository>
    """.trimIndent())
    val repositoryUrl = repository.toUri().toString()
    val planner = PluginBundleInstallPlanner(registry, emptyPluginSet(), build, repositoryUrl)
    val preview = planner.preview(bundle(included = listOf("root")).descriptor) as PluginBundleInstallPreview.Ready

    val plan = planner.resolveSelection(preview, preview.defaultSelection)
    assertThat(plan.selected.map { it.pluginId }).containsExactly(id("root"))
    val helper = plan.additional.single()
    assertThat(helper.plugin.pluginId).isEqualTo(id("helper"))
    assertThat(helper.plugin.repositoryName).isEqualTo(repositoryUrl)
    assertThat(plan.problems).isEmpty()
  }

  private fun planner(sources: TestSources, plugins: PluginSet = emptyPluginSet()): PluginBundleInstallPlanner =
    PluginBundleInstallPlanner(registry, plugins, build, BUNDLE_REPOSITORY, sources, plugins.initContext::isPluginDisabled)

  private fun emptyPluginSet(): PluginSet = PluginSetTestBuilder.fromDescriptors { emptyList() }.build(configureClassLoaders = false)

  private fun inventory(vararg ids: String, disabled: List<String>): PluginSet {
    val plugins = Files.createDirectory(directory.resolve("installed-plugins"))
    for (id in ids) {
      plugin(id) { name = id }.installAt(plugins)
    }
    return PluginSetTestBuilder.fromPath(plugins).withDisabledPlugins(*disabled.toTypedArray())
      .build(configureClassLoaders = false)
  }

  private fun bundle(
    bundleId: String = "go",
    included: List<String> = emptyList(),
    recommended: List<String> = emptyList(),
  ): PluginBundleDescriptorFile {
    val json = buildJsonObject {
      put("id", bundleId)
      put("name", "Go")
      put("vendor", "JetBrains")
      put("version", "1.0")
      put("description", "Go tools")
      put("included", JsonArray(included.map(::JsonPrimitive)))
      put("recommended", JsonArray(recommended.map(::JsonPrimitive)))
    }
    return json.toString().byteInputStream().use(PluginBundleDescriptorFile::read)
  }
}

private class TestSources(vararg plugins: PluginUiModel) : PluginBundleInstallSources {
  private val plugins = plugins.toList()
  val requests = mutableListOf<Pair<String?, Set<PluginId>>>()
  val moduleOwners = mutableMapOf<String, PluginId>()
  override val repositoryUrls: List<String?> = listOf(BUNDLE_REPOSITORY, null, OTHER_REPOSITORY)

  override fun findPlugins(repositoryUrl: String?, ids: Set<PluginId>): List<PluginUiModel> {
    requests.add(repositoryUrl to ids)
    return plugins.filter { it.repositoryName == repositoryUrl && it.pluginId in ids }
  }

  override fun findModuleOwner(moduleName: String): PluginId? = moduleOwners[moduleName]
}

private fun model(name: String, repositoryUrl: String?, vararg dependencies: String): PluginUiModel =
  PluginNodeModelBuilderFactory.createBuilder(id(name)).apply {
    setName(name)
    setVersion("1.0")
    if (repositoryUrl != null) setRepositoryName(repositoryUrl)
    for (dependency in dependencies) addDependency(dependency, false)
  }.build()

private fun id(name: String): PluginId = PluginId.getId(name)

private const val BUNDLE_REPOSITORY = "https://bundle.example.com/repo.xml"
private const val OTHER_REPOSITORY = "https://other.example.com/repo.xml"
