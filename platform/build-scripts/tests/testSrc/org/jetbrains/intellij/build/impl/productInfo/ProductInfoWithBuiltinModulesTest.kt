// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.productInfo

import com.intellij.platform.buildData.productInfo.CustomProperty
import com.intellij.platform.buildData.productInfo.ProductFlavorData
import com.intellij.platform.buildData.productInfo.ProductInfoData
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItem
import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItemKind
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.intellij.build.BuiltinModulesFileData
import org.junit.jupiter.api.Test
import java.time.LocalDate

private val LAYOUT = listOf(
  ProductInfoLayoutItem(name = "com.intellij", kind = ProductInfoLayoutItemKind.plugin, classPath = listOf("lib/app.jar")),
  ProductInfoLayoutItem(name = "com.intellij.modules.platform", kind = ProductInfoLayoutItemKind.pluginAlias),
  ProductInfoLayoutItem(name = "com.intellij.modules.os.linux", kind = ProductInfoLayoutItemKind.pluginAlias),
  ProductInfoLayoutItem(name = "intellij.platform.vcs", kind = ProductInfoLayoutItemKind.productModuleV2, classPath = listOf("lib/modules/vcs.jar")),
)

class ProductInfoWithBuiltinModulesTest {
  @Test
  fun `the keys of the built-in modules have the order and the form of the generator`() {
    val builtinModules = BuiltinModulesFileData(plugins = mutableListOf("com.intellij", "Git4Idea"), layout = LAYOUT, fileExtensions = mutableListOf("*.java", "*.kt"))

    val withoutModules = productInfo(builtinModules = null)
    val withModules = productInfo(builtinModules = builtinModules)

    assertThat(withoutModules).doesNotContain("bundledPlugins", "\"layout\"")
    val result = productInfoJsonWithBuiltinModules(withoutModules, builtinModules)
    assertThat(result).isEqualTo(withModules)
    // the generator writes no final newline and no empty class path of a plugin alias
    assertThat(result).doesNotEndWith("\n").doesNotContain("\"classPath\": []")
    assertThat(result.indexOf("\"flavors\"")).isLessThan(result.indexOf("\"layout\""))
    assertThat(result.indexOf("\"customProperties\"")).isLessThan(result.indexOf("\"bundledPlugins\""))
    // a second write replaces the keys
    assertThat(productInfoJsonWithBuiltinModules(withModules, builtinModules)).isEqualTo(withModules)
  }

  @Test
  fun `empty built-in modules write no key`() {
    val withoutModules = productInfo(builtinModules = null)
    assertThat(productInfoJsonWithBuiltinModules(withoutModules, BuiltinModulesFileData())).isEqualTo(withoutModules)
  }
}

/** Encodes a `product-info.json` file as [generateProductInfoJson] does, with the keys of [builtinModules]. */
private fun productInfo(builtinModules: BuiltinModulesFileData?): String {
  val data = ProductInfoData.create(
    name = "IDE",
    version = "2027.1",
    versionSuffix = "EAP",
    buildNumber = "271.1",
    productCode = "JB",
    envVarBaseName = "JETBRAINS",
    dataDirectoryName = "JetBrains2027.1",
    svgIconPath = "bin/jetbrains.svg",
    productVendor = "JetBrains",
    majorVersionReleaseDate = LocalDate.of(2027, 1, 1),
    minRequiredJavaVersion = 25,
    launch = listOf(
      ProductInfoLaunchData.create(
        os = "Linux",
        arch = "amd64",
        launcherPath = "bin/jetbrains",
        javaExecutablePath = "jbr/bin/java",
        vmOptionsFilePath = "bin/jetbrains64.vmoptions",
        bootClassPathJarNames = listOf("platform-loader.jar"),
        additionalJvmArguments = listOf("-Dide.arg=1"),
        mainClass = "com.intellij.idea.Main",
      )
    ),
    customProperties = listOf(CustomProperty(key = "source.git.revision", value = "abc")),
    bundledPlugins = builtinModules?.plugins ?: emptyList(),
    modules = builtinModules?.layout?.filter { it.kind == ProductInfoLayoutItemKind.pluginAlias }?.map { it.name } ?: emptyList(),
    fileExtensions = builtinModules?.fileExtensions ?: emptyList(),
    flavors = listOf(ProductFlavorData("minimal")),
    layout = builtinModules?.layout ?: emptyList(),
  )
  return jsonEncoder.encodeToString(ProductInfoData.serializer(), data)
}
