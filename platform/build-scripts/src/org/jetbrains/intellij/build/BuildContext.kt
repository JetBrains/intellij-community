// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItem
import com.intellij.platform.buildScripts.concurrency.TaskScope
import com.intellij.platform.buildScripts.concurrency.taskScope
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanBuilder
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.intellij.build.classPath.PluginBuildResult
import org.jetbrains.intellij.build.impl.DistributionBuilderState
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.plugins.PluginAutoPublishList
import org.jetbrains.intellij.build.io.DEFAULT_TIMEOUT
import org.jetbrains.intellij.build.productRunner.IntellijProductRunner
import org.jetbrains.intellij.build.telemetry.use
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import kotlin.time.Duration

interface BuildContext : CompilationContext {
  val lifetime: BuildLifetime

  override val httpSession: BuildHttpSession
    get() = lifetime.http

  val productProperties: ProductProperties
  val windowsDistributionCustomizer: WindowsDistributionCustomizer?
  val macDistributionCustomizer: MacDistributionCustomizer?
  val linuxDistributionCustomizer: LinuxDistributionCustomizer?
  val ohosDistributionCustomizer: OhosDistributionCustomizer?
  val proprietaryBuildTools: ProprietaryBuildTools

  val applicationInfo: ApplicationInfoProperties

  val isMacCodeSignEnabled: Boolean
    get() = !isStepSkipped(BuildOptions.MAC_SIGN_STEP) && proprietaryBuildTools.signTool.signNativeFileMode != SignNativeFileMode.DISABLED

  /**
   * IDE build number without product code (e.g. '251.500.10').
   * [org.jetbrains.intellij.build.impl.SnapshotBuildNumber.VALUE] by default.
   * May not match [com.intellij.util.text.SemVer].
   */
  val buildNumber: String

  /**
   * Build number used for all plugins being built.
   *
   * The value is [buildNumber] having:
   * * `SNAPSHOT` suffix replaced with a fixed number to match [com.intellij.util.text.SemVer];
   * * `.0` appended if [BuildContext.isNightlyBuild] to match [com.intellij.util.text.SemVer].
   *
   * See also [org.jetbrains.intellij.build.impl.PluginLayout.PluginLayoutSpec.withCustomVersion].
   */
  val pluginBuildNumber: String

  /**
   * Build number with product code (e.g. 'IC-251.500.10')
   */
  val fullBuildNumber: String

  /**
   * An identifier which will be used to form names for directories where configuration and caches will be stored, usually a product name
   * without spaces with an added version ('IntelliJIdea2016.1' for IntelliJ IDEA 2016.1)
   */
  val systemSelector: String

  /**
   * Names of JARs inside `IDE_HOME/lib` directory which need to be added to the JVM classpath to start the IDE.
   *
   * **Note**: In terms of JVM, these JARs form a regular classpath (`-cp`), not a boot classpath (`-Xbootclasspath`).
   */
  var bootClassPathJarNames: List<String>

  /**
   * Specifies name of Java class which should be used to start the IDE.
   */
  val ideMainClassName: String

  /**
   * Specifies whether the new modular loader should be used in the IDE distributions, see [ProductProperties.rootModuleForModularLoader] and
   * [BuildOptions.useModularLoader].
   */
  val useModularLoader: Boolean

  /**
   * Specifies whether the runtime module repository should be added to the distributions, see [BuildOptions.generateRuntimeModuleRepository].
   */
  val generateRuntimeModuleRepository: Boolean

  /**
   * Returns main modules' names of plugins bundled with the product.
   * In IDEs, which use path-based loader, this list is specified manually in [org.jetbrains.intellij.build.productLayout.ProductModulesLayout.bundledPluginModules] property.
   */
  fun getBundledPluginModules(): List<String>

  /**
   * Returns the list of the built-in modules that the product reports about itself.
   * Returns null when the build skips [BuildOptions.PROVIDED_MODULES_LIST_STEP], or when it builds no distribution.
   *
   * The first caller pays the start of the headless IDE, because the start needs a packed development distribution.
   * The build of the distributions asks for the list early, so the start runs beside the packaging.
   * The start runs on a virtual thread of its own, and every caller blocks its own virtual thread until the list is ready.
   */
  fun builtinModules(): BuiltinModulesFileData?

  val appInfoXml: String

  /**
   * [BuildPaths.artifactDir]/[ApplicationInfoProperties.productCode]-plugins/
   */
  val nonBundledPlugins: Path

  /**
   * [nonBundledPlugins]/auto-uploading/
   *
   * See [org.jetbrains.intellij.build.productLayout.ProductModulesLayout.buildAllCompatiblePlugins]
   */
  val nonBundledPluginsToBePublished: Path

  /**
   * Add the file to be copied into an application. [DistFile.relativePath] starts at the distribution root.
   */
  fun addDistFile(file: DistFile)

  /**
   * @return sorted [DistFile] collection
   */
  fun getDistFiles(os: OsFamily?, arch: JvmArchitecture?, libcImpl: LibcImpl?): Collection<DistFile>

  /**
   * Returns `true` when the distribution has [file]: the file exists, or the packer planned the jar under
   * [BuildOptions.planOnlyPackaging]. Call it instead of [Files.exists] for a jar that the packer writes.
   */
  @Internal
  fun hasDistributionFile(file: Path): Boolean = Files.exists(file)

  fun patchInspectScript(path: Path)

  /**
   * Unlike VM options produced by [org.jetbrains.intellij.build.impl.VmOptionsGenerator],
   * these are hard-coded into launchers and aren't supposed to be changed by a user.
   */
  fun getAdditionalJvmArguments(
    os: OsFamily,
    arch: JvmArchitecture,
    isScript: Boolean = false,
    isPortableDist: Boolean = false,
    isQodana: Boolean = false,
  ): List<String>

  fun signFiles(files: List<Path>, options: PersistentMap<String, String> = persistentMapOf()) {
    proprietaryBuildTools.signTool.signFiles(files = files, context = this, options = options)
  }

  /**
   * Creates a copy of this context with [org.jetbrains.intellij.build.ProductProperties] changed to a frontend variant (JetBrains Client) properties.
   * This is necessary to generate launchers and other data for the embedded frontend process in a distribution of the full IDE.
   */
  @Internal
  fun getEmbeddedFrontendProductContext(): BuildContext?

  /**
   * Returns descriptors of plugins that are not bundled with the IDE, but used from the frontend process started from the IDE.
   * The layout fills the descriptor cache of [platformLayout]. Read the result with the same layout.
   */
  @Internal
  fun getLayoutOfAdditionalFrontendOnlyPlugins(platformLayout: PlatformLayout): List<PluginBuildResult>

  fun getContentModuleFilter(): ContentModuleFilter

  val isEmbeddedFrontendEnabled: Boolean

  fun shouldBuildDistributions(): Boolean

  fun shouldBuildDistributionForOS(os: OsFamily, arch: JvmArchitecture): Boolean

  fun createCopyForProduct(productProperties: ProductProperties, projectHomeForCustomizers: Path, prepareForBuild: Boolean = true): BuildContext

  /**
   * Creates a copy of this context that computes the content report of the distribution and writes no jar, see
   * [BuildOptions.planOnlyPackaging].
   *
   * The copy has the same product, paths and artifact directory. It skips [stepsToSkip] in addition to the skipped steps of
   * this context, and its sign tool signs nothing. This context keeps its options.
   */
  @Internal
  fun createCopyForPlanOnlyPackaging(stepsToSkip: Collection<String>): BuildContext

  fun reportDistributionBuildNumber()

  fun cleanupJarCache()

  /**
   * Creates an instance of [IntellijProductRunner] which can be used to run the IDE being built with some command.
   * @param additionalPluginModules main modules of non-bundled plugins, which should be loaded inside the IDE process
   */
  fun createProductRunner(additionalPluginModules: List<String> = emptyList()): IntellijProductRunner

  fun runProcess(
    args: List<String>,
    workingDir: Path? = null,
    timeout: Duration = DEFAULT_TIMEOUT,
    additionalEnvVariables: Map<String, String> = emptyMap(),
    attachStdOutToException: Boolean = false,
  )

  val pluginAutoPublishList: PluginAutoPublishList

  val isNightlyBuild: Boolean

  @Internal
  fun distributionState(): DistributionBuilderState
}

internal val BuildContext.isLanguageServer: Boolean
  get() = productProperties.platformPrefix == "IntelliJServer"

// To be removed
internal fun BuildContext.add64IfNeeded(s: String): String =
  if (isLanguageServer) s else "${s}64"

/**
 * Runs a build step under a span, unless the step is skipped or fails. The step is a group of forks: a `fork` inside it
 * starts a task on a virtual thread, and the step ends when every fork has ended.
 *
 * A failed step is recorded and reported, and `null` is returned. A cancel of the caller, an [InterruptedException] or a
 * [CancellationException], is not a failure of the step and is rethrown.
 */
inline fun <T> CompilationContext.executeStep(
  spanBuilder: SpanBuilder,
  stepId: String,
  crossinline step: TaskScope.(Span) -> T,
): T? {
  return spanBuilder.use { span ->
    try {
      options.buildStepListener.onStart(stepId, messages)
      if (isStepSkipped(stepId)) {
        span.addEvent("skip '$stepId' step")
        options.buildStepListener.onSkipping(stepId, messages)
        null
      }
      else {
        taskScope {
          val scopeResult = step(span)
          join { scopeResult }
        }
      }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: InterruptedException) {
      throw e
    }
    catch (e: Throwable) {
      span.recordException(e)
      options.buildStepListener.onFailure(stepId, e, messages)
      null
    }
    finally {
      options.buildStepListener.onCompletion(stepId, messages)
    }
  }
}

@Serializable
class BuiltinModulesFileData(
  @JvmField val plugins: MutableList<String> = mutableListOf(),
  @JvmField var layout: List<ProductInfoLayoutItem> = emptyList(),
  @JvmField val fileExtensions: MutableList<String> = mutableListOf(),
)

sealed interface DistFileContent {
  fun readAsStringForDebug(): String
}

data class LocalDistFileContent(@JvmField val file: Path, @JvmField val isExecutable: Boolean = false) : DistFileContent {
  override fun readAsStringForDebug(): String = Files.newInputStream(file).readNBytes(1024).decodeToString()

  override fun toString(): String = "LocalDistFileContent(file=$file, isExecutable=$isExecutable)"
}

/**
 * The content of a dist file in memory, as an ordered list of segments.
 *
 * The variants of one file share the segments that they have in common. A reader gets one array for the duration of its write only.
 * Two contents are equal when their concatenated bytes are equal, whatever the segment boundaries are.
 */
class InMemoryDistFileContent private constructor(private val segments: List<ByteArray>) : DistFileContent {
  constructor(data: ByteArray) : this(listOf(data))

  companion object {
    /**
     * Creates the content from [segments] in their order. Empty segments are dropped. The arrays are not copied.
     */
    fun ofSegments(segments: List<ByteArray>): InMemoryDistFileContent = InMemoryDistFileContent(segments.filter { it.isNotEmpty() })
  }

  val size: Int = segments.sumOf { it.size }

  /**
   * Returns the segment itself if there is only one segment, else a new array with the concatenated segments.
   * The caller must not change the returned array.
   */
  fun readAllBytes(): ByteArray {
    when (segments.size) {
      0 -> return ByteArray(0)
      1 -> return segments.first()
    }

    val result = ByteArray(size)
    var offset = 0
    for (segment in segments) {
      System.arraycopy(segment, 0, result, offset, segment.size)
      offset += segment.size
    }
    return result
  }

  fun writeTo(out: OutputStream) {
    for (segment in segments) {
      out.write(segment)
    }
  }

  override fun readAsStringForDebug(): String {
    val limit = size.coerceAtMost(1024)
    val out = ByteArrayOutputStream(limit)
    for (segment in segments) {
      val remaining = limit - out.size()
      if (remaining <= 0) {
        break
      }
      out.write(segment, 0, segment.size.coerceAtMost(remaining))
    }
    return out.toString(Charsets.UTF_8)
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) {
      return true
    }
    if (other !is InMemoryDistFileContent || size != other.size) {
      return false
    }
    if (segments.size == 1 && other.segments.size == 1) {
      return segments.first().contentEquals(other.segments.first())
    }
    return readAllBytes().contentEquals(other.readAllBytes())
  }

  override fun hashCode(): Int {
    // the same function as ByteArray.contentHashCode, applied over all segments in order
    var result = 1
    for (segment in segments) {
      for (b in segment) {
        result = 31 * result + b
      }
    }
    return result
  }

  override fun toString(): String = "InMemoryDistFileContent(size=$size)"
}

data class DistFile(
  @JvmField val content: DistFileContent,
  @JvmField val relativePath: String,
  @JvmField val os: OsFamily? = null,
  @JvmField val libcImpl: LibcImpl? = null,
  @JvmField val arch: JvmArchitecture? = null,
)
