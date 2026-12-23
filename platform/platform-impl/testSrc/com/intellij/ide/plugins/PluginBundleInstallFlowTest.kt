// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.unified.PluginBundleInstallFlow
import com.intellij.openapi.components.service
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.fail
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
@TestApplication
internal class PluginBundleInstallFlowTest {
  @TempDir
  lateinit var directory: Path

  private val registry get() = PluginBundleRegistry(directory)

  @AfterEach
  fun removeUpdateSource() {
    service<PluginBundleUpdateSources>().remove(BUNDLE_ID)
  }

  @Test
  fun `a bundle with only an installed record takes its repository from the update sources`(): Unit = timeoutRunBlocking {
    service<PluginBundleUpdateSources>()[BUNDLE_ID] = BUNDLE_REPOSITORY

    val flow = PluginBundleInstallFlow.prepare(registry, repositoryEntry = null, installed = bundle().descriptor, suggestion = true)

    // The bundle has no repository record, so the flow has no descriptor file and it writes no installed record.
    assertThat(flow.file).isNull()
    assertThat(flow.repositoryUrl).isEqualTo(BUNDLE_REPOSITORY)
    assertThat(flow.readyPreview { fail("The preview of a compatible bundle gives no message, and it reported '$it'") })
      .isInstanceOf(PluginBundleInstallPreview.Ready::class.java)
  }

  @Test
  fun `a bundle with an unknown update source goes to Marketplace`(): Unit = timeoutRunBlocking {
    val flow = PluginBundleInstallFlow.prepare(registry, repositoryEntry = null, installed = bundle().descriptor, suggestion = true)

    assertThat(service<PluginBundleUpdateSources>()[BUNDLE_ID]).isNull()
    assertThat(flow.repositoryUrl).isNull()
  }

  @Test
  fun `the repository record gives the descriptor file and its repository`(): Unit = timeoutRunBlocking {
    val descriptorFile = directory.resolve("go-1.0.json")
    descriptorFile.writeText(bundleJson())
    // The record of the repository wins over the update source of an earlier install.
    service<PluginBundleUpdateSources>()[BUNDLE_ID] = OTHER_REPOSITORY
    val entry = PluginBundleRepositoryEntry(
      id = BUNDLE_ID, name = "Go", vendor = "JetBrains", version = "1.0",
      buildRange = PluginBundleBuildRange(null, null), included = emptyList(), recommended = emptyList(), replaces = null,
      repositoryUrl = BUNDLE_REPOSITORY, descriptorUri = descriptorFile.toUri(),
    )

    val flow = PluginBundleInstallFlow.prepare(registry, entry)

    assertThat(flow.file?.descriptor?.id).isEqualTo(BUNDLE_ID)
    assertThat(flow.repositoryUrl).isEqualTo(BUNDLE_REPOSITORY)
  }

  @Test
  fun `a bundle without a repository record and without an installed record fails`(): Unit = timeoutRunBlocking {
    val error = runCatching { PluginBundleInstallFlow.prepare(registry, repositoryEntry = null) }.exceptionOrNull()

    assertThat(error).isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("no repository record")
  }

  @Test
  fun `an installed bundle outside the suggestion mode gives no plan and no message`(): Unit = timeoutRunBlocking {
    val installed = bundle()
    assertThat(registry.registerIfAbsent(installed)).isTrue()

    val flow = PluginBundleInstallFlow.prepare(registry, repositoryEntry = null, installed = installed.descriptor)

    assertThat(flow.preview).isInstanceOf(PluginBundleInstallPreview.AlreadyInstalled::class.java)
    // The Plugins page shows Uninstall for such a bundle, so the user needs no message.
    assertThat(flow.readyPreview { fail("An installed bundle gives no message, and it reported '$it'") }).isNull()
  }

  @Test
  fun `an incompatible bundle reports the error of the install`(): Unit = timeoutRunBlocking {
    val incompatible = bundle(since = "999.0").descriptor

    val flow = PluginBundleInstallFlow.prepare(registry, repositoryEntry = null, installed = incompatible, suggestion = true)

    assertThat(flow.preview).isEqualTo(PluginBundleInstallPreview.IncompatibleBuild)
    val messages = mutableListOf<String>()
    assertThat(flow.readyPreview { messages.add(it) }).isNull()
    assertThat(messages).containsExactly(IdeBundle.message("plugin.bundles.install.incompatible"))
  }

  /** A bundle without an included plugin. Such a bundle needs no repository request for a candidate. */
  private fun bundle(since: String? = null): PluginBundleDescriptorFile =
    bundleJson(since).byteInputStream().use(PluginBundleDescriptorFile::read)

  private fun bundleJson(since: String? = null): String = buildJsonObject {
    put("id", BUNDLE_ID.value)
    put("name", "Go")
    put("vendor", "JetBrains")
    put("version", "1.0")
    put("description", "Go tools")
    if (since != null) put("since", since)
    put("included", JsonArray(emptyList()))
    put("recommended", JsonArray(emptyList()))
  }.toString()
}

private val BUNDLE_ID = PluginBundleId("go")
private const val BUNDLE_REPOSITORY = "https://bundle.example.com/repo.xml"
private const val OTHER_REPOSITORY = "https://other.example.com/repo.xml"
