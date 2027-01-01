// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.pycharm

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.plus
import org.jetbrains.intellij.build.ApplicationInfoProperties
import org.jetbrains.intellij.build.FileAssociation
import org.jetbrains.intellij.build.LinuxDistributionCustomizer
import org.jetbrains.intellij.build.MacDistributionCustomizer
import org.jetbrains.intellij.build.SharedDistFile
import org.jetbrains.intellij.build.WindowsDistributionCustomizer
import org.jetbrains.intellij.build.impl.qodana.QodanaProductProperties
import org.jetbrains.intellij.build.knownMissingModuleDependencies
import org.jetbrains.intellij.build.productLayout.CommunityModuleSets
import org.jetbrains.intellij.build.productLayout.CommunityProductFragments
import org.jetbrains.intellij.build.productLayout.ProductModulesContentSpec
import org.jetbrains.intellij.build.productLayout.productModules
import org.jetbrains.intellij.build.python.PythonCommunityPluginModules
import org.jetbrains.intellij.build.windowsCustomizer
import org.jetbrains.intellij.build.zipSourcesOfModules
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class PyCharmCommunityProperties(private val communityHome: Path) : PyCharmPropertiesBase(enlargeWelcomeScreen = true) {
  override val customProductCode: String
    get() = "PC"

  init {
    platformPrefix = "PyCharmCore"
    applicationInfoModule = "intellij.pycharm.community"
    brandingResourcePaths = listOf(communityHome.resolve("python/resources"))
    customJvmMemoryOptions = persistentMapOf("-Xms" to "256m", "-Xmx" to "1500m")
    scrambleMainJar = false

    imagesDirectoryPath = communityHome.resolve("python/build/images")

    productLayout.productImplementationModules = listOf(
      "intellij.platform.starter",
      "intellij.pycharm.community",
    )
    productLayout.bundledPluginModules +=
      sequenceOf(
        PythonCommunityPluginModules.BASIC_PLUGIN_MAIN_MODULE_NAME, // the Python parser and the AST-only PSI; PythonCore depends on it
        PythonCommunityPluginModules.MAIN_MODULE_NAME, // Python language
        "intellij.pycharm.community.customization", // Convert Intellij to PyCharm
        "intellij.pycharm.community.customization.shared",
        "intellij.vcs.github.plugin",
        "intellij.vcs.gitlab") +
      Files.readAllLines(communityHome.resolve("python/build/plugin-list.txt"))

    productLayout.skipUnresolvedContentModules = true

    baseDownloadUrl = "https://download.jetbrains.com/python/"

    mavenArtifacts.forIdeModules = true
    mavenArtifacts.additionalModules = mavenArtifacts.additionalModules.addingAll(listOf(
      "intellij.java.compiler.antTasks",
      "intellij.platform.testFramework.common",
      "intellij.platform.testFramework.junit5",
      "intellij.platform.testFramework.teamCity",
      "intellij.platform.testFramework",
      "intellij.platform.testFramework.structureView",
      "intellij.platform.testFramework.buildView",
    ))
    additionalVmOptions = persistentListOf("-Dllm.show.ai.promotion.window.on.start=false")
    qodanaProductProperties = QodanaProductProperties("QDPYC", "Qodana Community for Python")
  }

  override fun getProductContentDescriptor(): ProductModulesContentSpec = productModules {
    // Module capability aliases
    alias("com.intellij.modules.pycharm.community")
    alias("com.intellij.modules.python-core-capable")
    alias("com.intellij.modules.python-classic-capable")
    alias("com.intellij.platform.ide.provisioner")

    // Content modules
    module("intellij.platform.ide.newUiOnboarding")
    module("intellij.ide.startup.importSettings")
    // the sqlite JDBC driver `importSettings` needs; private, so plugins bundle their own copy of it
    privateModule("intellij.libraries.sqlite")

    // Module sets
    moduleSet(CommunityModuleSets.ideCommon())
    // the bundled Compose plugin needs the Compose runtime
    moduleSet(CommunityModuleSets.composeRuntime())
    moduleSet(CommunityModuleSets.popups())
    moduleSet(CommunityModuleSets.platformResourceDefaults())
    moduleSet(CommunityModuleSets.rdCommon())

    // PyCharm Core fragment (includes platformLangBaseFragment, module aliases, and pycharm-core.xml)
    include(CommunityProductFragments.pycharmCoreFragment())

    embeddedModule("intellij.pycharm.community.ide.customization")

    allowMissingDependencies(knownMissingModuleDependencies)
    allowMissingDependencies("intellij.platform.commercial.dependencies")
    allowMissingDependencies("intellij.libraries.kotlin.logging")
    bundledPlugins(productLayout.bundledPluginModules)
  }

  override fun sharedDistFiles(): List<SharedDistFile> {
    val referenceCards = listOf("ReferenceCard.pdf", "ReferenceCardForMac.pdf").map { name ->
      SharedDistFile(label = "@community//python:help/$name", relativePath = "help/$name") { target, context ->
        Files.copy(context.paths.communityHomeDir.resolve("python/help/$name"), target, StandardCopyOption.REPLACE_EXISTING)
      }
    }
    val licenses = listOf("LICENSE.txt", "NOTICE.txt").map { name ->
      SharedDistFile(label = "@community//:$name", relativePath = "license/$name") { target, context ->
        Files.copy(context.paths.communityHomeDir.resolve(name), target, StandardCopyOption.REPLACE_EXISTING)
      }
    }
    return referenceCards + licenses + listOf(
      SharedDistFile(label = "@community//python/build:pycharm_openapi_sources", relativePath = "lib/src/pycharm-openapi-src.zip") { target, context ->
        zipSourcesOfModules(
          modules = listOf("intellij.python.community", "intellij.python.psi"),
          targetFile = target,
          includeLibraries = false,
          context = context,
        )
      },
    )
  }

  override fun getSystemSelector(appInfo: ApplicationInfoProperties, buildNumber: String): String {
    return "PyCharmCE${appInfo.majorVersion}.${appInfo.minorVersionMainPart}"
  }

  override fun getBaseArtifactName(appInfo: ApplicationInfoProperties, buildNumber: String): String = "pycharmPC-$buildNumber"

  override fun createWindowsCustomizer(projectHome: Path): WindowsDistributionCustomizer = windowsCustomizer(communityHome) {
    fileAssociations = SUPPORTED_FILE_EXTENSIONS

    fullName { "PyCharm Open Source" }
    installDirName = "PyCharm OSS"

    uninstallFeedbackUrl { appInfo ->
      "https://www.jetbrains.com/pycharm/uninstall/?version=${appInfo.productCode}-${appInfo.majorVersion}.${appInfo.minorVersion}"
    }
  }

  override fun createMacCustomizer(projectHome: Path): MacDistributionCustomizer = object : MacDistributionCustomizer() {
    init {
      bundleIdentifier = "com.jetbrains.pycharm.ce"
      fileAssociations = SUPPORTED_FILE_EXTENSIONS.map {
        FileAssociation(it)
      }
    }

    override fun getRootDirectoryName(appInfo: ApplicationInfoProperties, buildNumber: String): String = "PyCharm OSS.app"

    override fun getCustomIdeaProperties(appInfo: ApplicationInfoProperties): Map<String, String> = mapOf(
      "ide.mac.useNativeClipboard" to "false"
    )
  }

  override fun createLinuxCustomizer(projectHome: Path): LinuxDistributionCustomizer = object : LinuxDistributionCustomizer() {
    override fun getRootDirectoryName(appInfo: ApplicationInfoProperties, buildNumber: String): String = "pycharm-oss"
  }

  override fun getOutputDirectoryName(appInfo: ApplicationInfoProperties): String = "pycharm-ce"
}
