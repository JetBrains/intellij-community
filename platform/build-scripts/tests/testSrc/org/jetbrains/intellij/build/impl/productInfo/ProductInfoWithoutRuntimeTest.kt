// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.productInfo

import com.intellij.platform.buildData.productInfo.CustomCommandLaunchData
import com.intellij.platform.buildData.productInfo.CustomProperty
import com.intellij.platform.buildData.productInfo.ProductFlavorData
import com.intellij.platform.buildData.productInfo.ProductInfoData
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ProductInfoWithoutRuntimeTest {
  @Test
  fun `the file without the runtime is the file that the generator writes for launches without a java executable`() {
    val withRuntime = productInfo(javaExecutablePath = "jbr/bin/java", flavors = listOf("jbr17", "light"))
    val withoutRuntime = productInfo(javaExecutablePath = null, flavors = listOf("light"))

    assertThat(productInfoJsonWithoutRuntime(withRuntime)).isEqualTo(withoutRuntime)
  }

  @Test
  fun `a flavor list with only the runtime flavor goes away`() {
    val withRuntime = productInfo(javaExecutablePath = "../jbr/Contents/Home/bin/java", flavors = listOf("jbr17"))
    val withoutRuntime = productInfo(javaExecutablePath = null, flavors = emptyList())

    assertThat(productInfoJsonWithoutRuntime(withRuntime)).isEqualTo(withoutRuntime)
    assertThat(withoutRuntime).doesNotContain("flavors")
  }
}

/** Encodes a `product-info.json` file as [generateProductInfoJson] does. */
private fun productInfo(javaExecutablePath: String?, flavors: List<String>): String {
  val launch = listOf("amd64", "aarch64").map { arch ->
    ProductInfoLaunchData.create(
      os = "Linux",
      arch = arch,
      launcherPath = "bin/idea",
      javaExecutablePath = javaExecutablePath,
      vmOptionsFilePath = "bin/idea64.vmoptions",
      bootClassPathJarNames = listOf("platform-loader.jar", "util.jar"),
      additionalJvmArguments = listOf("-Dide.arg=1"),
      mainClass = "com.intellij.idea.Main",
      startupWmClass = "jetbrains-idea",
      customCommands = listOf(CustomCommandLaunchData(commands = listOf("thinClient"), vmOptionsFilePath = "bin/client.vmoptions")),
    )
  }
  val data = ProductInfoData.create(
    name = "IDE",
    version = "2027.1",
    versionSuffix = "EAP",
    buildNumber = "271.1",
    productCode = "IU",
    envVarBaseName = "IDEA",
    dataDirectoryName = "IntelliJIdea2027.1",
    svgIconPath = "bin/idea.svg",
    productVendor = "JetBrains",
    majorVersionReleaseDate = LocalDate.of(2027, 1, 1),
    minRequiredJavaVersion = 25,
    launch = launch,
    customProperties = listOf(CustomProperty("revision", "abc")),
    bundledPlugins = listOf("com.intellij.java"),
    modules = emptyList(),
    fileExtensions = listOf("*.java"),
    flavors = flavors.map { ProductFlavorData(it) },
    layout = emptyList(),
  )
  return jsonEncoder.encodeToString(ProductInfoData.serializer(), data)
}
