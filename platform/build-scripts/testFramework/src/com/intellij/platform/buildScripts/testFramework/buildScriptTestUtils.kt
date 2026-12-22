// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.testFramework

import com.intellij.platform.buildScripts.concurrency.TaskScope
import com.intellij.platform.buildScripts.concurrency.taskScope
import org.jetbrains.intellij.build.BuildLifetime
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials
import com.intellij.platform.buildScripts.testFramework.binaryReproducibility.BuildArtifactsReproducibilityTest
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.util.ExceptionUtilRt
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import java.util.concurrent.CancellationException
import org.assertj.core.api.SoftAssertions
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.ProprietaryBuildTools
import org.jetbrains.intellij.build.dependencies.TeamCityHelper.isUnderTeamCity
import org.jetbrains.intellij.build.getDevModeOrTestBuildDateInSeconds
import org.jetbrains.intellij.build.impl.buildNonBundledPlugins
import org.jetbrains.intellij.build.impl.buildDistributions
import org.jetbrains.intellij.build.impl.createBuildContext
import org.jetbrains.intellij.build.telemetry.JaegerJsonSpanExporterManager
import org.jetbrains.intellij.build.telemetry.TraceManager
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import org.junit.jupiter.api.TestInfo
import org.opentest4j.TestAbortedException
import java.net.http.HttpConnectTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.OnErrorResult
import kotlin.io.path.copyToRecursively
import kotlin.io.path.exists
import kotlin.io.path.name

fun createBuildOptionsForTest(
  productProperties: ProductProperties,
  homeDir: Path,
  testInfo: TestInfo? = null,
): BuildOptions {
  return createBuildOptionsForTest(homeDir = homeDir, outDir = createTestBuildOutDir(productProperties), testInfo = testInfo)
}

fun createBuildOptionsForTest(
  homeDir: Path,
  outDir: Path,
  testInfo: TestInfo? = null,
): BuildOptions {
  val options = BuildOptions(
    cleanOutDir = false,
    //TODO: figure out what to do on bazel
    // affects org.jetbrains.intellij.build.impl.CompilationContextImpl.overrideClassesOutputDirectory
    useCompiledClassesFromProjectOutput = true,
    jarCacheDir = homeDir.resolve("out/dev-run/jar-cache"),
    buildDateInSeconds = getDevModeOrTestBuildDateInSeconds(),
  )
  customizeBuildOptionsForTest(options = options, outDir = outDir, testInfo = testInfo)
  return options
}

fun createTestBuildOutDir(productProperties: ProductProperties): Path {
  return Files.createTempDirectory("test-build-${productProperties.baseFileName}")
}

fun customizeBuildOptionsForTest(options: BuildOptions, outDir: Path, testInfo: TestInfo?) {
  options.isTestBuild = true
  options.buildStepsToSkip += listOf(
    BuildOptions.LIBRARY_URL_CHECK_STEP,
    BuildOptions.TEAMCITY_ARTIFACTS_PUBLICATION_STEP,
    BuildOptions.OS_SPECIFIC_DISTRIBUTIONS_STEP,
    BuildOptions.LINUX_TAR_GZ_WITHOUT_BUNDLED_RUNTIME_STEP,
    BuildOptions.WIN_SIGN_STEP,
    BuildOptions.MAC_SIGN_STEP,
    BuildOptions.CHECKSUM_SIGN_STEP,
    BuildOptions.MAC_NOTARIZE_STEP,
    BuildOptions.MAC_DMG_STEP,
  )
  options.buildUnixSnaps = false
  options.outRootDir = outDir
  options.useCompiledClassesFromProjectOutput = true
  options.compilationLogEnabled = false
  if (testInfo != null && isUnderTeamCity) {
    options.buildStepListener = BuildStepTeamCityListener(testInfo)
  }
}

val packagingContentBuildStepsToSkip: PersistentSet<String> = persistentSetOf(
  BuildOptions.MAVEN_ARTIFACTS_STEP,
  BuildOptions.SEARCHABLE_OPTIONS_INDEX_STEP,
  BuildOptions.BROKEN_PLUGINS_LIST_STEP,
  BuildOptions.FUS_METADATA_BUNDLE_STEP,
  BuildOptions.SCRAMBLING_STEP,
  BuildOptions.PREBUILD_SHARED_INDEXES,
  BuildOptions.SOURCES_ARCHIVE_STEP,
  BuildOptions.VERIFY_CLASS_FILE_VERSIONS,
  BuildOptions.ARCHIVE_PLUGINS,
  BuildOptions.WINDOWS_EXE_INSTALLER_STEP,
  BuildOptions.REPAIR_UTILITY_BUNDLE_STEP,
  SoftwareBillOfMaterials.STEP_ID,
  BuildOptions.LINUX_ARTIFACTS_STEP,
  BuildOptions.THIRD_PARTY_LIBRARIES_LIST_STEP,
  BuildOptions.LOCALIZE_STEP,
  BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED,
  // the test writes no product-info.json and publishes no artifact, and the compatible plugins no longer need the headless IDE start
  BuildOptions.PROVIDED_MODULES_LIST_STEP,
  "JupyterFrontEndResourcesGenerator",
)

fun customizeBuildOptionsForPackagingContentTest(
  options: BuildOptions,
  targetOs: PersistentList<OsFamily> = OsFamily.ALL,
  buildStepsToSkip: Collection<String> = packagingContentBuildStepsToSkip,
) {
  // reproducible content report
  options.randomSeedNumber = 42
  options.skipCustomResourceGenerators = true
  options.targetOs = targetOs
  options.targetArch = null
  options.buildStepsToSkip += buildStepsToSkip
  options.useReleaseCycleRelatedBundlingRestrictions = false
}

inline fun createBuildContext(
  homeDir: Path,
  productProperties: ProductProperties,
  buildTools: ProprietaryBuildTools = ProprietaryBuildTools.DUMMY,
  lifetime: BuildLifetime,
  buildOptionsCustomizer: (BuildOptions) -> Unit = {},
): BuildContext {
  val options = createBuildOptionsForTest(productProperties, homeDir)
  buildOptionsCustomizer(options)
  return createBuildContext(lifetime = lifetime, projectHome = homeDir, productProperties = productProperties, proprietaryBuildTools = buildTools, options = options)
}

fun runTestBuild(
  homePath: Path,
  productProperties: ProductProperties,
  buildTools: ProprietaryBuildTools,
  testInfo: TestInfo,
  onSuccess: (BuildContext) -> Unit = {},
  buildOptionsCustomizer: (BuildOptions) -> Unit = {},
) {
  runTestBuild(
    homeDir = homePath,
    productProperties = productProperties,
    testInfo = testInfo,
    buildTools = buildTools,
    isReproducibilityTestAllowed = true,
    onSuccess = onSuccess,
    buildOptionsCustomizer = buildOptionsCustomizer,
  )
}

fun runTestBuild(
  homeDir: Path,
  productProperties: ProductProperties,
  testInfo: TestInfo,
  buildTools: ProprietaryBuildTools = ProprietaryBuildTools.DUMMY,
  isReproducibilityTestAllowed: Boolean = true,
  checkIntegrityOfEmbeddedFrontend: Boolean = true,
  checkPrivatePluginModulesAreNotPublic: Boolean = true,
  build: (BuildContext) -> Unit = { buildDistributions(context = it) },
  onSuccess: (BuildContext) -> Unit = {},
  buildOptionsCustomizer: (BuildOptions) -> Unit = {},
): Unit = taskScope {
  if (isReproducibilityTestAllowed && BuildArtifactsReproducibilityTest.isEnabled) {
    val reproducibilityTest = BuildArtifactsReproducibilityTest()
    repeat(reproducibilityTest.iterations) { iterationNumber ->
      fork("test build iteration $iterationNumber") {
        BuildLifetime().use { lifetime ->
          doRunTestBuild(
            context = createBuildContext(
              lifetime = lifetime,
              projectHome = homeDir,
              productProperties = productProperties,
              setupTracer = false,
              proprietaryBuildTools = buildTools,
              options = createBuildOptionsForTest(productProperties = productProperties, homeDir = homeDir, testInfo = testInfo).also {
                buildOptionsCustomizer(it)
                reproducibilityTest.configure(it)
              },
            ),
            traceSpanName = "${testInfo.spanName}#${iterationNumber}",
            writeTelemetry = false,
            checkIntegrityOfEmbeddedFrontend = checkIntegrityOfEmbeddedFrontend,
            checkPrivatePluginModulesAreNotPublic = checkPrivatePluginModulesAreNotPublic,
            checkThatBundledPluginInFrontendArePresent = checkIntegrityOfEmbeddedFrontend,
            build = { context ->
              build(context)
              onSuccess(context)
              reproducibilityTest.iterationFinished(iterationNumber, context)
            },
          )
        }
      }
    }
  }
  else {
    BuildLifetime().use { lifetime ->
      doRunTestBuild(
        context = createBuildContext(
          lifetime = lifetime,
          projectHome = homeDir,
          productProperties = productProperties,
          setupTracer = false,
          proprietaryBuildTools = buildTools,
          options = createBuildOptionsForTest(productProperties = productProperties, homeDir = homeDir, testInfo = testInfo).also { buildOptionsCustomizer(it) },
        ),
        writeTelemetry = true,
        checkIntegrityOfEmbeddedFrontend = checkIntegrityOfEmbeddedFrontend,
        checkThatBundledPluginInFrontendArePresent = checkIntegrityOfEmbeddedFrontend,
        checkPrivatePluginModulesAreNotPublic = checkPrivatePluginModulesAreNotPublic,
        traceSpanName = testInfo.spanName,
        build = { context ->
          build(context)
          onSuccess(context)
        },
      )
    }
  }
  join()
}

fun runNonBundledPluginsBuildTest(
  homeDir: Path,
  productProperties: ProductProperties,
  traceSpanName: String,
  mainPluginModules: List<String>,
  dependencyModules: List<String> = emptyList(),
  buildTools: ProprietaryBuildTools = ProprietaryBuildTools.DUMMY,
  buildOptionsCustomizer: (BuildOptions) -> Unit = {},
  onSuccess: (BuildContext) -> Unit = {},
) {
  BuildLifetime().use { lifetime ->

    doRunTestBuild(
      context = createBuildContext(
        lifetime = lifetime,
        projectHome = homeDir,
        productProperties = productProperties,
        setupTracer = false,
        proprietaryBuildTools = buildTools,
        options = createBuildOptionsForTest(productProperties = productProperties, homeDir = homeDir).also {
          buildOptionsCustomizer(it)
        },
      ),
      traceSpanName = traceSpanName,
      writeTelemetry = true,
      checkIntegrityOfEmbeddedFrontend = false,
      checkThatBundledPluginInFrontendArePresent = false,
      checkPrivatePluginModulesAreNotPublic = false,
      build = { context ->
        buildNonBundledPlugins(mainPluginModules = mainPluginModules, context = context, dependencyModules = dependencyModules)
        onSuccess(context)
      },
    )

  }
}

// FIXME: test reproducibility
fun runTestBuild(
  testInfo: TestInfo,
  context: () -> BuildContext,
  checkThatBundledPluginInFrontendArePresent: Boolean = true,
  checkPrivatePluginModulesAreNotPublic: Boolean = true,
  build: (BuildContext) -> Unit = { buildDistributions(it) },
) {
  doRunTestBuild(
    context = context(),
    traceSpanName = testInfo.spanName,
    writeTelemetry = true,
    checkIntegrityOfEmbeddedFrontend = true,
    checkThatBundledPluginInFrontendArePresent = checkThatBundledPluginInFrontendArePresent,
    checkPrivatePluginModulesAreNotPublic = checkPrivatePluginModulesAreNotPublic,
    build = build,
  )
}

private val defaultLogFactory = Logger.getFactory()

internal fun <T> doRunTestBuild(
  context: BuildContext,
  closeLifetime: Boolean = true,
  traceSpanName: String,
  writeTelemetry: Boolean,
  checkIntegrityOfEmbeddedFrontend: Boolean,
  checkThatBundledPluginInFrontendArePresent: Boolean,
  checkPrivatePluginModulesAreNotPublic: Boolean = true,
  cleanupJarCache: Boolean = true,
  build: (context: BuildContext) -> T,
): T {
  var outDir: Path? = null
  var traceFile: Path? = null
  var buildFailure: Throwable? = null
  val buildLogsDir = TestLoggerFactory.getTestLogDir().resolve("${context.productProperties.baseFileName}-$traceSpanName")
  Logger.setFactory(TestLoggerFactory::class.java)
  try {
    return spanBuilder(traceSpanName).use { span ->
      if (cleanupJarCache) {
        context.cleanupJarCache()
      }
      outDir = context.paths.buildOutputDir
      span.setAttribute("outDir", outDir.toString())
      if (writeTelemetry) {
        traceFile = buildLogsDir.resolve("trace.json").also {
          JaegerJsonSpanExporterManager.setOutput(file = it, addShutDownHook = false)
        }
      }
      try {
        val result = build(context)

        val softly = SoftAssertions()
        taskScope {
          if (checkIntegrityOfEmbeddedFrontend && context.generateRuntimeModuleRepository) {
            checkEmbeddedFrontendIntegrity(checkThatBundledPluginInFrontendArePresent = checkThatBundledPluginInFrontendArePresent, softly = softly, context = context)
          }
          if (checkPrivatePluginModulesAreNotPublic) {
            fork("check private plugin modules") {
              checkPrivatePluginModulesAreNotPublic(context, softly)
            }
          }
          join()
        }
        softly.assertAll()

        result
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Throwable) {
        if (e !is FileComparisonFailedError) {
          span.recordException(e)
        }
        span.setStatus(StatusCode.ERROR)

        copyLogs(context, buildLogsDir)

        if (ExceptionUtilRt.causedBy(e, HttpConnectTimeoutException::class.java)) {
          throw TestAbortedException("failed to load data for build scripts", e)
        }
        else {
          throw e
        }
      }
    }
  }
  catch (failure: Throwable) {
    buildFailure = failure
    throw failure
  }
  finally {
    var interrupted = Thread.interrupted()
    var cleanupFailure: Throwable? = null
    fun clean(action: () -> Unit) {
      try {
        action()
      }
      catch (failure: Throwable) {
        val previous = buildFailure ?: cleanupFailure
        if (previous == null) cleanupFailure = failure else if (previous !== failure) previous.addSuppressed(failure)
      }
      finally {
        interrupted = Thread.interrupted() || interrupted
      }
    }
    if (closeLifetime) clean { context.lifetime.close() }
    // close debug logging to prevent locking of the output directory on Windows
    clean { context.messages.close() }

    if (traceFile != null) {
      // the span processor is shared by every test of the JVM, so only the file of this test closes
      clean { TraceManager.flush() }
      clean { JaegerJsonSpanExporterManager.closeOutput() }
      println("Performance report is written to $traceFile")
    }

    /**
     * Overridden in [org.jetbrains.intellij.build.impl.JpsCompilationRunner.runBuild]
     */
    clean { Logger.setFactory(defaultLogFactory) }

    try {
      outDir?.also(NioFiles::deleteRecursively)
    }
    catch (e: Throwable) {
      System.err.println("cannot cleanup $outDir:")
      e.printStackTrace(System.err)
    }
    if (interrupted) Thread.currentThread().interrupt()
    cleanupFailure?.let { throw it }
  }
}

/**
 * Checks the embedded frontend of a distribution that the build scripts did not build. [repositoryFiles] are its runtime module repositories.
 */
fun checkEmbeddedFrontendOfDistribution(context: BuildContext, repositoryFiles: List<Path>, softly: SoftAssertions) {
  taskScope {
    checkEmbeddedFrontendIntegrity(checkThatBundledPluginInFrontendArePresent = true, softly = softly, context = context, repositoryFiles = repositoryFiles)
    join()
  }
}

private fun TaskScope.checkEmbeddedFrontendIntegrity(
  checkThatBundledPluginInFrontendArePresent: Boolean,
  softly: SoftAssertions,
  context: BuildContext,
  repositoryFiles: List<Path> = RuntimeModuleRepositoryChecker.findRepositoryFiles(context),
) {
  val frontendRootModule = context.productProperties.embeddedFrontendRootModule ?: return
  RuntimeModuleRepositoryChecker.checkProductModules(productModulesModule = frontendRootModule, context = context, softly = softly, repositoryFiles = repositoryFiles)
  if (checkThatBundledPluginInFrontendArePresent) {
    RuntimeModuleRepositoryChecker.checkBundledPluginsArePresent(
      productModulesModule = frontendRootModule,
      context = context,
      isEmbeddedVariant = true,
      softly = softly,
      repositoryFiles = repositoryFiles,
    )
  }
  fork("check embedded frontend integrity") {
    RuntimeModuleRepositoryChecker.checkIntegrityOfEmbeddedFrontend(frontendRootModule, context, softly, repositoryFiles)
  }
  fork("check keymap plugins of the embedded frontend") {
    checkKeymapPluginsAreBundledWithFrontend(frontendRootModule, context, softly)
  }
}

private fun checkKeymapPluginsAreBundledWithFrontend(
  jetBrainsClientMainModule: String,
  context: BuildContext,
  softly: SoftAssertions,
) {
  val productModules = loadRawProductModulesFromOutput(jetBrainsClientMainModule, context.outputProvider)
  val keymapPluginModulePrefix = "intellij.keymap."
  val keymapPluginsBundledWithFrontend = productModules.bundledPluginMainModules
    .asSequence()
    .map { it.name }
    .filter { it.startsWith(keymapPluginModulePrefix) }
    .toList()
  val keymapPluginsBundledWithMonolith = context.getBundledPluginModules().filter { it.startsWith(keymapPluginModulePrefix) }
  softly.assertThat(keymapPluginsBundledWithFrontend)
    .describedAs(
      "Frontend variant of ${context.applicationInfo.productNameWithEdition} must bundle the same keymap plugins as the full IDE for consistency. " +
      "Change 'bundled-plugins' in 'META-INF/$jetBrainsClientMainModule/product-modules.xml' to fix this."
    )
    .containsExactlyInAnyOrder(*keymapPluginsBundledWithMonolith.toTypedArray())
}

@OptIn(ExperimentalPathApi::class)
private fun copyLogs(context: BuildContext, buildLogsDir: Path) {
  try {
    if (context.paths.logDir.exists()) {
      Files.createDirectories(buildLogsDir)
      context.paths.logDir.copyToRecursively(buildLogsDir, followLinks = false, onError = { source, target, exception ->
        Span.current().addEvent("failed to copy log file: ${source.name} -> ${target.name}: ${exception.message}")
        OnErrorResult.SKIP_SUBTREE
      })
    }

    val debugLogText = context.messages.getDebugLog()
    if (!debugLogText.isNullOrEmpty()) {
      val targetFile = buildLogsDir.resolve("test-build-debug.log")
      Files.writeString(targetFile, debugLogText)
      Span.current().addEvent("debug log copied to $targetFile")
    }
  }
  catch (e: Throwable) {
    Span.current().addEvent("failed to copy debug log: ${e.message}")
    e.printStackTrace(System.err)
  }
}

val TestInfo.spanName: String
  get() = "${testClass.get().simpleName}.${testMethod.orElse(null)?.name ?: "unknown"}"
