// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.plugins.newui.PluginNodeModelBuilderFactory
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.ide.plugins.unified.StandaloneInstallOperations
import com.intellij.ide.plugins.unified.StandalonePluginBundleInstall
import com.intellij.ide.plugins.unified.StandalonePluginBundleInstall.InstallOutcome
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.updateSettings.impl.PluginDownloader
import com.intellij.openapi.util.BuildNumber
import com.intellij.platform.pluginSystem.testFramework.PluginSetTestBuilder
import com.intellij.platform.testFramework.plugins.installAt
import com.intellij.platform.testFramework.plugins.plugin
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The install of a plan outside the Plugins page, see [StandalonePluginBundleInstall.installPlan].
 *
 * @see PluginBundleInstallPlannerTest for the plan of a suggestion
 */
// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@TestApplication
internal class StandalonePluginBundleInstallTest {
  @TempDir
  lateinit var directory: Path

  private val build = BuildNumber.fromString("271.100")!!

  @Test
  fun `a plan without a plugin and without a plugin to enable starts no install`(): Unit = timeoutRunBlocking {
    val operations = TestInstallOperations()

    val outcome = StandalonePluginBundleInstall.installPlan(selection(), preview(), build, operations)

    assertThat(outcome).isEqualTo(InstallOutcome.NOT_STARTED)
    assertThat(operations.calls).isEmpty()
  }

  @Test
  fun `the install enables the disabled included plugins before it starts`(): Unit = timeoutRunBlocking {
    val installed = inventory("disabled", "enabled")
    // The preview holds both plugins, and the user enabled one of them after the preview.
    val preview = preview(installed.values.toList())
    val operations = TestInstallOperations(disabled = listOf(id("disabled")))
    val root = model("root", BUNDLE_REPOSITORY)

    val outcome = StandalonePluginBundleInstall.installPlan(selection(root), preview, build, operations)

    assertThat(outcome).isEqualTo(InstallOutcome.INSTALLED)
    assertThat(operations.calls).containsExactly("enable [disabled]", "install [root, disabled, enabled]")
    assertThat(operations.disabled).isEmpty()
    // A plugin of a custom repository needs its repository record in the installer.
    assertThat(operations.customPlugins).containsExactly(id("root"))
  }

  @Test
  fun `the install undoes the early enable when the installer refuses it`(): Unit = timeoutRunBlocking {
    val installed = inventory("disabled", "enabled")
    val preview = preview(installed.values.toList())
    val operations = TestInstallOperations(disabled = listOf(id("disabled")), result = null)

    val outcome = StandalonePluginBundleInstall.installPlan(selection(model("root", BUNDLE_REPOSITORY)), preview, build, operations)

    assertThat(outcome).isEqualTo(InstallOutcome.NOT_STARTED)
    assertThat(operations.calls).containsExactly("enable [disabled]", "install [root, disabled, enabled]", "disable [disabled]")
    // The undo gives back the state of the user. The plugin that the user enabled stays enabled.
    assertThat(operations.disabled).containsExactly(id("disabled"))
  }

  @Test
  fun `a plan without a download enables no plugin before the installer runs`(): Unit = timeoutRunBlocking {
    val installed = inventory("disabled")
    val operations = TestInstallOperations(disabled = listOf(id("disabled")))

    val outcome = StandalonePluginBundleInstall.installPlan(selection(), preview(installed.values.toList()), build, operations)

    // The installer carries the enable, because it asks about no disabled dependency of a downloaded plugin.
    assertThat(outcome).isEqualTo(InstallOutcome.INSTALLED)
    assertThat(operations.calls).containsExactly("install [disabled]")
    assertThat(operations.customPlugins).isEmpty()
  }

  @Test
  fun `the install reports the failure of the installer`(): Unit = timeoutRunBlocking {
    val operations = TestInstallOperations(result = false)

    val outcome = StandalonePluginBundleInstall.installPlan(selection(model("root", null)), preview(), build, operations)

    assertThat(outcome).isEqualTo(InstallOutcome.FAILED)
    assertThat(operations.calls).containsExactly("install [root]")
    // The plugin comes from Marketplace, so the installer needs no repository record.
    assertThat(operations.customPlugins).isEmpty()
  }

  private fun selection(vararg plugins: PluginUiModel) =
    PluginBundleInstallSelection(plugins.toList(), additional = emptyList(), problems = emptyList())

  /** A preview that enables each plugin of [toEnable]. */
  private fun preview(toEnable: List<PluginMainDescriptor> = emptyList()): PluginBundleInstallPreview.Ready {
    val entries = toEnable.map {
      PluginBundleInstallEntry(it.pluginId, included = true, status = PluginBundleEntryStatus.DISABLED,
                               installed = it, candidates = emptyList(), userDisabled = true)
    }
    return PluginBundleInstallPreview.Ready(entries, enablesDisabled = true)
  }

  private fun inventory(vararg ids: String): Map<PluginId, PluginMainDescriptor> {
    val plugins = Files.createDirectory(directory.resolve("installed-plugins"))
    for (id in ids) {
      plugin(id) {
        name = id
        version = "1.0"
      }.installAt(plugins)
    }
    val pluginSet = PluginSetTestBuilder.fromPath(plugins).withDisabledPlugins(*ids).build(configureClassLoaders = false)
    val byId = pluginSet.allPlugins.associateBy { it.pluginId }
    return ids.associate { id(it) to byId.getValue(id(it)) }
  }
}

/**
 * A [StandaloneInstallOperations] that records its calls. [disabled] holds the plugins that the user disabled, and
 * [result] is the result of the installer, or `null` for an installer that refuses the install.
 */
private class TestInstallOperations(
  disabled: List<PluginId> = emptyList(),
  private val result: Boolean? = true,
) : StandaloneInstallOperations {
  /** The plugins that the user disabled now. */
  val disabled: MutableSet<PluginId> = disabled.toMutableSet()

  /** The calls in their order, for example `enable [go]`. */
  val calls: MutableList<String> = mutableListOf()

  /** The plugins of a custom repository of the last install. */
  var customPlugins: List<PluginId> = emptyList()
    private set

  override fun isDisabled(pluginId: PluginId): Boolean = pluginId in disabled

  override fun setEnabled(plugins: List<PluginMainDescriptor>, enabled: Boolean) {
    calls.add("${if (enabled) "enable" else "disable"} ${plugins.ids()}")
    if (enabled) disabled.removeAll(plugins.map { it.pluginId }.toSet()) else disabled.addAll(plugins.map { it.pluginId })
  }

  override fun startInstall(
    downloaders: List<PluginDownloader>,
    customPlugins: List<PluginNode>,
    onResult: (Boolean) -> Unit,
  ): Boolean {
    calls.add("install ${downloaders.joinToString(", ", "[", "]") { it.id.idString }}")
    this.customPlugins = customPlugins.map { it.pluginId }
    val result = result ?: return false
    onResult(result)
    return true
  }
}

private fun List<PluginMainDescriptor>.ids(): String = joinToString(", ", "[", "]") { it.pluginId.idString }

private fun model(name: String, repositoryUrl: String?): PluginUiModel =
  PluginNodeModelBuilderFactory.createBuilder(id(name)).apply {
    setName(name)
    setVersion("1.0")
    if (repositoryUrl != null) setRepositoryName(repositoryUrl)
  }.build()

private fun id(name: String): PluginId = PluginId.getId(name)

private const val BUNDLE_REPOSITORY = "https://bundle.example.com/repo.xml"
