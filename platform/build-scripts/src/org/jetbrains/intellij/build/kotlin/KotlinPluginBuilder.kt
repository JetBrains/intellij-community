// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceJavaStaticMethodWithKotlinAnalog")

package org.jetbrains.intellij.build.kotlin

import io.opentelemetry.api.trace.Span
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.createBuildTasks
import org.jetbrains.intellij.build.impl.DataPluginVersionEvaluator
import org.jetbrains.intellij.build.impl.DescriptorMarker
import org.jetbrains.intellij.build.impl.DescriptorMarkerPatcher
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.PluginVersionEvaluatorResult
import org.jetbrains.intellij.build.impl.createBuildContext
import java.nio.file.Path

abstract class KotlinPluginBuilder(val kind: KotlinPluginKind = System.getProperty("kotlin.plugin.kind")?.let(KotlinPluginKind::valueOf) ?: KotlinPluginKind.IJ) {
  enum class KotlinPluginKind { IJ, AS, MI, Fleet }

  companion object {
    /**
     * Module which contains META-INF/plugin.xml
     */
    const val MAIN_KOTLIN_PLUGIN_MODULE: String = "intellij.kotlin.plugin"
    const val BASIC_KOTLIN_PLUGIN_MODULE: String = "intellij.kotlin.basic.plugin"

    private val KOTLINC_LIBRARY_MODULES = java.util.List.of(
      "intellij.libraries.kotlinc.kotlin.analysis.api.implementation",
      "intellij.libraries.kotlinc.kotlin.analysis.api.platform.interface",
      "intellij.libraries.kotlinc.kotlin.analysis.api.scripting.support",
      "intellij.libraries.kotlinc.kotlin.script.runtime",
      "intellij.libraries.kotlinc.kotlin.scripting.common",
      "intellij.libraries.kotlinc.kotlin.scripting.compiler.impl",
      "intellij.libraries.kotlinc.kotlin.scripting.dependencies",
      "intellij.libraries.kotlinc.kotlin.scripting.jvm",
      "intellij.libraries.kotlinc.allopen.compiler.plugin",
      "intellij.libraries.kotlinc.noarg.compiler.plugin",
      "intellij.libraries.kotlinc.sam.with.receiver.compiler.plugin",
      "intellij.libraries.kotlinc.lombok.compiler.plugin",
      "intellij.libraries.kotlinc.compose.compiler.plugin",
      "intellij.libraries.kotlinc.js.plain.objects.compiler.plugin",
      "intellij.libraries.kotlinc.kotlin.dataframe.compiler.plugin",
      "intellij.libraries.kotlinc.parcelize.compiler.plugin",
      "intellij.libraries.kotlinc.scripting.compiler.plugin",
      "intellij.libraries.kotlinc.assignment.compiler.plugin",
      "intellij.libraries.kotlinc.kotlinx.serialization.compiler.plugin",
    )

    private val LIBRARIES_UNPACKED = java.util.List.of(
      "kotlinc.kotlin-gradle-statistics",
      "kotlinc.kotlin-build-tools-api",
      "kotlinc.kotlin-build-tools-impl",
      "kotlinc.kotlin-build-tools-cri-impl",
    )

    private val LIBRARIES = java.util.List.of(
      "vavr",
      "javax-inject",
      // The IDE hands the jar of this library over to the build process, so the library cannot be part of the main jar
      "kotlinc.kotlin-build-tools-api-jps",
    )

  }

  open fun kotlinPlugin(addition: ((PluginLayout.PluginLayoutSpec) -> Unit)? = null): PluginLayout {
    return PluginLayout.plugin(MAIN_KOTLIN_PLUGIN_MODULE) { spec ->
      spec.directoryName = "Kotlin"
      spec.mainJarName = "kotlin-plugin.jar"

      basePluginsAndLibraries(spec)

      // The legacy Kotlin JPS plugin of the bundled Kotlin version, which a project of that version builds with, see
      // KotlinPluginLayout.jpsPluginClasspath. `jps/` is not on the plugin classpath: the IDE hands the jar over to the
      // build process itself.
      spec.withProjectLibrary("kotlinc.kotlin-jps-plugin-classpath", "jps/kotlin-jps-plugin.jar")
      spec.withModule("intellij.libraries.kotlinc.kotlin.main.kts", "main-kts/kotlin-main-kts.jar")
      withKotlincInPluginDirectory(spec = spec)
      for (script in listOf("kotlin", "kotlinc", "kotlinc-js", "kotlinc-jvm")) {
        spec.withExecutable("kotlinc/bin/$script")
      }

      spec.withCustomVersion(KotlinPluginVersion(kind))

      if (kind == KotlinPluginKind.AS) {
        spec.withRawPluginXmlPatcher(
          DescriptorMarkerPatcher(
            listOf(
              DescriptorMarker(
                literal = "<!-- IJ/AS-DEPENDENCY-PLACEHOLDER -->",
                replacement = """<plugin id="com.intellij.modules.androidstudio"/>""",
              )
            )
          )
        )
      }

      addition?.invoke(spec)
    }
  }

  fun kotlinBasicPlugin(): PluginLayout {
    return PluginLayout.pluginAuto(listOf(
      BASIC_KOTLIN_PLUGIN_MODULE,
      "intellij.libraries.kotlinc.kotlin.analysis.api.syntax.implementation",
      "intellij.libraries.kotlinc.kotlin.analysis.api.syntax.surface",
    ))
  }

  fun basePluginsAndLibraries(spec: PluginLayout.PluginLayoutSpec) {
    spec.withModules(KOTLINC_LIBRARY_MODULES)
    for (libraryName in LIBRARIES_UNPACKED) {
      spec.withProjectLibraryUnpackedIntoJar(libraryName, spec.mainJarName)
    }
    for (library in LIBRARIES) {
      spec.withProjectLibrary(library)
    }
  }

  fun build(home: Path, properties: ProductProperties) {
    org.jetbrains.intellij.build.BuildLifetime().use { lifetime ->
      val context = createBuildContext(
        setupTracer = true,
        projectHome = home,
        productProperties = properties,
        options = BuildOptions(enableEmbeddedFrontend = false),
        lifetime = lifetime,
      )
      createBuildTasks(context).buildNonBundledPlugins(listOf(BASIC_KOTLIN_PLUGIN_MODULE, MAIN_KOTLIN_PLUGIN_MODULE))
    }
  }

  fun kotlinScriptingPlugin(addition: ((PluginLayout.PluginLayoutSpec) -> Unit)? = null): PluginLayout {
    val mainModuleName = "intellij.kotlin.jsr223.plugin"
    return PluginLayout.pluginWithCustomLayout(mainModuleName) { spec ->
      spec.directoryName = "KotlinScripting"
      spec.mainJarName = "kotlin-scripting-plugin.jar"

      spec.withModule("intellij.kotlin.jsr223")
      spec.withModule("intellij.kotlin.ide.kotlinc")
      spec.withModule("intellij.libraries.kotlinc.kotlin.analysis.api.implementation")
      spec.withModule("intellij.libraries.kotlinc.kotlin.analysis.api.platform.interface")
      spec.withModule("intellij.libraries.kotlinc.kotlin.analysis.api.scripting.support")
      spec.withModule("intellij.libraries.kotlinc.kotlin.analysis.api.syntax.implementation")
      spec.withModule("intellij.libraries.kotlinc.kotlin.analysis.api.syntax.surface")

      withKotlincInPluginDirectory(spec = spec)

      spec.withProjectLibraryUnpackedIntoJar("kotlinc.kotlin-build-tools-api", spec.mainJarName)
      spec.withProjectLibraryUnpackedIntoJar("kotlinc.kotlin-build-tools-impl", spec.mainJarName)
      spec.withProjectLibraryUnpackedIntoJar("kotlinc.kotlin-build-tools-cri-impl", spec.mainJarName)

      addition?.invoke(spec)
    }
  }
}

private fun withKotlincInPluginDirectory(libName: String = "kotlin-dist", target: String = "kotlinc", spec: PluginLayout.PluginLayoutSpec) {
  val distLibName = "kotlinc.$libName"
  spec.withLibraryResources(libraryName = distLibName, relativeOutputPath = target)
}

object CommunityKotlinPluginBuilder : KotlinPluginBuilder()

/**
 * The Kotlin plugin's version: the IDE build version, then the plugin kind.
 *
 * A class and not a lambda, so that the distribution descriptor plan can state [versionSuffix] as data. [evaluate]
 * keeps the two branches a released build needs. A `kotlin.plugin.since` and `kotlin.plugin.until` pair states a
 * compatibility range of its own, and a build version that already holds `IJ` takes the kind spliced in rather than
 * appended. A Bazel dev fragment sets no such property and stamps a build version of the `<baseline>.<date>.<counter>`
 * shape, so neither branch runs there.
 */
private class KotlinPluginVersion(private val kind: KotlinPluginBuilder.KotlinPluginKind) : DataPluginVersionEvaluator {
  override val versionSuffix: String
    get() = "-$kind"

  override fun evaluate(
    pluginXmlSupplier: () -> String,
    context: BuildContext,
  ): PluginVersionEvaluatorResult {
    val pluginVersion = context.pluginBuildNumber
    // in kt-branches we have own since and until versions
    val sinceBuild = System.getProperty("kotlin.plugin.since")
    val untilBuild = System.getProperty("kotlin.plugin.until")
    val sinceUntil = if (sinceBuild != null && untilBuild != null) sinceBuild to untilBuild else null
    if (pluginVersion.contains("IJ")) {
      // The pluginVersion looks like XXX.YYYY.ZZ-IJ
      val version = pluginVersion.replace("IJ", kind.toString())
      Span.current().addEvent("Kotlin plugin IJ version: $version")
      return PluginVersionEvaluatorResult(pluginVersion = version, sinceUntil = sinceUntil)
    }
    // IJ installer configurations.
    return PluginVersionEvaluatorResult(pluginVersion = "$pluginVersion$versionSuffix", sinceUntil = sinceUntil)
  }
}
