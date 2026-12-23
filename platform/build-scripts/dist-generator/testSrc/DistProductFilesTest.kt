// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The product files and the values that they share, see [renderProductFiles]. */
class DistProductFilesTest {
  private fun product(name: String, files: List<String>, vmOptions: String = "-Xmx1g", base: String? = null, rootModule: String? = null): ProductFile {
    return ProductFile(
      product = name,
      packagePath = "products/$name",
      fileName = name,
      family = "IDE",
      base = base,
      facts = starlarkStruct(
        "plan" to starlarkStruct(
          "platform_assets" to StarlarkDict(HOST_PLATFORMS.associateWith { platform ->
            StarlarkList(files.map { StarlarkCall("file", emptyMap(), listOf(starlarkText("//$it:$platform"), starlarkText("bin/$it"))) })
          }),
          "launch" to starlarkStruct("model" to StarlarkDict(listOfNotNull(
            "vmOptions" to starlarkStrings(listOf(vmOptions)),
            rootModule?.let { "rootModule" to starlarkText(it) },
          ).toMap())),
        ),
      ),
    )
  }

  private fun render(vararg products: ProductFile): Map<String, String> = renderProductFiles(products.asList(), CommunityDistHalf)

  @Test
  fun `a product states only the difference from the table of most products`() {
    val files = render(product("a", listOf("x", "y")), product("b", listOf("x", "y")), product("c", listOf("x", "z")))

    assertThat(files.keys).containsExactly(DIST_PRODUCT_VALUES_RELATIVE_PATH, "products/a/a.bzl", "products/b/b.bzl", "products/c/c.bzl")
    assertThat(files.getValue("products/a/a.bzl")).contains("platform_assets = PLATFORM_FILES,", "\"vmOptions\": VM_OPTIONS_IDE")
    assertThat(files.getValue("products/c/c.bzl"))
      .contains("PLATFORM_FILES,\n")
      .contains("file(\"//z:linux_x64\", \"bin/z\")")
      .contains("remove = {")
      .doesNotContain("//x:")
  }

  @Test
  fun `an edit of one product changes only its file`() {
    val others = arrayOf(product("a", listOf("x")), product("b", listOf("x")), product("c", listOf("x")))
    val base = render(*others, product("d", listOf("x")))
    val changed = render(*others, product("d", listOf("x", "own"), vmOptions = "-Xmx4g"))

    assertThat(changed.filter { (path, text) -> base.get(path) != text }.keys).containsExactly("products/d/d.bzl")
  }

  @Test
  fun `a product with a base states only the different values`() {
    val files = render(
      product("a", listOf("x"), rootModule = "intellij.a"),
      product("b", listOf("x"), rootModule = "intellij.b", base = "a"),
      product("c", listOf("x"), base = "a"),
    )

    assertThat(files.getValue("products/b/b.bzl"))
      .contains("load(\"//products/a:a.bzl\", BASE = \"PRODUCT\")")
      .contains("([\"plan\", \"launch\", \"model\", \"rootModule\"], \"intellij.b\"),")
      .doesNotContain("platform_assets")
    assertThat(files.getValue("products/c/c.bzl")).contains("removed = [").contains("[\"plan\", \"launch\", \"model\", \"rootModule\"]")
  }

  @Test
  fun `the run deletes the file of a product that has no plan`(@TempDir root: Path) {
    val directory = Files.createDirectories(root.resolve("products/a"))
    Files.writeString(directory.resolve("a.bzl"), "x\n\nPRODUCT = struct()\n")
    Files.writeString(directory.resolve("old.bzl"), "x\n\nPRODUCT = struct()\n")
    Files.writeString(directory.resolve("defs.bzl"), "x = 1\n")

    assertThat(staleProductFiles(root, listOf("products/a", "products/none"), written = setOf("products/a/a.bzl"))).containsExactly("products/a/old.bzl")
  }

  @Test
  fun `a residual jar states only its modules and its libraries`() {
    val jar = ResidualPlatformJar(modules = listOf("@community//platform/util"), libraries = listOf("@lib//:libraries-util"))

    assertThat(renderStarlark(residualJarFacts(jar))).isEqualTo("""struct(modules = ["@community//platform/util"], libraries = ["@lib//:libraries-util"])""")
    assertThat(renderStarlark(residualJarFacts(ResidualPlatformJar(modules = emptyList(), libraries = listOf("@lib//:swingx")))))
      .isEqualTo("""struct(libraries = ["@lib//:swingx"])""")
  }
}
