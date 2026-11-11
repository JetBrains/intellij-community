// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.platform.testFramework.PluginBuilder
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.http.localhostHttpServer
import com.intellij.testFramework.junit5.http.url
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestApplication
internal class PluginInstallOperationPolicyTest {
  private val testDisposable = disposableFixture()
  private val tempDir = tempPathFixture()
  private val serverFixture = localhostHttpServer()

  @Test
  fun `the policy checks the vendor of the downloaded plugin`() {
    val archive = tempDir.get().resolve("vendor-plugin.zip")
    PluginBuilder().id("com.example.vendor").version("1.0").additionalXmlContent("<vendor>Denied Corp</vendor>").buildZip(archive)
    val data = Files.readAllBytes(archive)
    val server = serverFixture.get()
    server.createContext("/vendor-plugin.zip") { exchange ->
      exchange.sendResponseHeaders(200, data.size.toLong())
      exchange.responseBody.write(data)
      exchange.close()
    }
    val policy = VendorDenyingPolicy("Denied Corp")
    ExtensionTestUtil.maskExtensions(PluginManagementPolicy.EP, listOf(policy), testDisposable.get())
    // the repository announces the plugin without its vendor
    val node = PluginNode(PluginId.getId("com.example.vendor")).apply {
      version = "1.0"
      downloadUrl = "vendor-plugin.zip"
      repositoryName = server.url
    }

    val operation = PluginInstallOperation(listOf(node), emptyList(), PluginEnabler.HEADLESS, EmptyProgressIndicator())
    operation.setAllowInstallWithoutRestart(true)
    operation.run()

    assertEquals(listOf(null, "Denied Corp"), policy.checkedVendors)
    assertFalse(operation.isSuccess)
    assertTrue(operation.pendingDynamicPluginInstalls.isEmpty())
    assertTrue(operation.installedDependentPlugins.isEmpty())
  }
}

private class VendorDenyingPolicy(private val deniedVendor: String) : PluginManagementPolicy {
  val checkedVendors = mutableListOf<String?>()

  override fun isUpgradeAllowed(localDescriptor: IdeaPluginDescriptor?, remoteDescriptor: IdeaPluginDescriptor?): Boolean = true

  override fun isDowngradeAllowed(localDescriptor: IdeaPluginDescriptor?, remoteDescriptor: IdeaPluginDescriptor?): Boolean = true

  override fun canEnablePlugin(descriptor: IdeaPluginDescriptor?): Boolean = descriptor?.vendor != deniedVendor

  override fun canInstallPlugin(descriptor: IdeaPluginDescriptor?): Boolean {
    checkedVendors += descriptor?.vendor
    return descriptor?.vendor != deniedVendor
  }

  override fun isInstallFromDiskAllowed(): Boolean = true
}
