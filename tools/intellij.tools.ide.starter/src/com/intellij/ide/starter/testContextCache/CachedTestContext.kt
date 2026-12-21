package com.intellij.ide.starter.testContextCache

import com.intellij.ide.starter.ide.IDERemDevTestContext
import com.intellij.ide.starter.ide.IDETestContext
import com.intellij.ide.starter.ide.InstalledIde
import com.intellij.ide.starter.ide.setFrontendEventLogsMetadataCustomPath
import com.intellij.ide.starter.models.VMOptions
import com.intellij.ide.starter.path.FrontendIDEDataPaths
import com.intellij.ide.starter.path.GlobalPaths
import com.intellij.ide.starter.path.IDEDataPaths
import com.intellij.ide.starter.project.NoProject
import com.intellij.ide.starter.testContextCache.utils.ProjectFilesRestorer
import com.intellij.ide.starter.utils.createInMemoryDirectory
import com.intellij.tools.ide.performanceTesting.commands.SdkObject
import com.intellij.tools.ide.util.common.PrintFailuresMode
import com.intellij.tools.ide.util.common.logOutput
import com.intellij.tools.ide.util.common.withRetryOrThrowBlocking
import com.intellij.util.io.copyRecursively
import org.jetbrains.annotations.ApiStatus
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.outputStream
import kotlin.io.path.relativeTo
import kotlin.time.Duration.Companion.seconds

/**
 * One entry of [TestContextCache]: the test context of a prepared project.
 *
 * Every current test context created from [testContext] shares its `system` directory, so the indexes of one launch
 * serve the next.
 *
 * The entry captures the prepared state of the project files when it is created, after the setup and before any IDE
 * start. Every way of reuse rewinds the project files to it before its first IDE start, so a test of one way never
 * starts on the files that a test of the other way left.
 */
class CachedTestContext internal constructor(val testContext: IDETestContext) {
  /**
   * The project files right after the setup. It also tracks the build roots, because no IDE has built anything yet.
   * It lives as long as the process, so a later snapshot of the project can share its unchanged files.
   */
  @ApiStatus.Internal
  val preparedProjectFiles: ProjectFilesRestorer? =
    if (testContext.testCase.projectInfo == NoProject) {
      null
    }
    else {
      ProjectFilesRestorer(testContext.resolvedProjectHome, excludedDirectories = emptySet()).apply { captureSnapshot() }
    }

  /**
   * Whether a restore wrote to the project files while no IDE has refreshed its VFS for them yet.
   *
   * A restore writes with plain file-system calls, so the IDE does not see it. The restore runs before the test
   * starts an IDE, so the refresh waits for that IDE, and this flag carries the need across.
   */
  private val projectFilesVfsRefreshPending = AtomicBoolean(false)

  /** The current test context that [createCurrentTestContext] created last. */
  private var lastCurrentTestContext: IDETestContext? = null

  /**
   * Creates a current test context over this entry, in the directory [contextDirName].
   *
   * [testContext] stays the baseline location, for example `out/ide-tests/cache/IU-LOCAL/hello-world/config`.
   * The returned context uses the test home of the test class, for example
   * `out/ide-tests/tests/IU-LOCAL/SearchEverywhereUiTest/config`. It gets a copy of `config`, `plugins`, and the VM
   * options of [testContext], and it shares the `system` directory of [testContext].
   * The copy of `config` holds the SDK of the test case from the context before, see [keepTestCaseSdk].
   */
  fun createCurrentTestContext(contextDirName: String): IDETestContext {
    lastCurrentTestContext?.let(::keepTestCaseSdk)
    val cachedContext = testContext
    val currentTestContext = when (cachedContext) {
      is IDERemDevTestContext -> {
        val backendContext = cachedContext.copyIntoCurrentTestContext(contextDirName)
        val frontendContext = cachedContext.frontendIDEContext.copyIntoCurrentTestContext(contextDirName)
        IDERemDevTestContext.from(backendContext, frontendContext)
          .setFrontendEventLogsMetadataCustomPath(backendContext.paths.eventLogMetadataDir)
      }

      else -> cachedContext.copyIntoCurrentTestContext(contextDirName)
    }
    currentTestContext.overrideOwnDirectories()
    lastCurrentTestContext = currentTestContext
    return currentTestContext
  }

  /**
   * Adds the SDK of the test case from the `config` of [previous] to the `config` of [testContext], if it has no such SDK.
   *
   * `%setupSDK` registers the SDK only in the `config` of its test. The project model in the shared `system` directory
   * keeps the name of the SDK. Without the SDK in `config`, the IDE looks for the SDK and sets it up on the EDT.
   */
  private fun keepTestCaseSdk(previous: IDETestContext) {
    val sdk = testContext.testCase.sdk ?: return
    val source = previous.paths.configDir.resolve(JDK_TABLE_PATH)
    if (!source.isRegularFile()) {
      logKeptNoSdk(sdk, "${previous.paths.testHome} has no $JDK_TABLE_PATH")
      return
    }
    val target = testContext.paths.configDir.resolve(JDK_TABLE_PATH)
    val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    val table = if (target.isRegularFile()) target.inputStream().use(builder::parse) else builder.newDocument()
    if (table.jdks().any { it.isSdk(sdk) }) return
    val jdk = source.inputStream().use(builder::parse).jdks().firstOrNull { it.isSdk(sdk) }
    if (jdk == null) {
      logKeptNoSdk(sdk, "$JDK_TABLE_PATH of ${previous.paths.testHome} has no SDK with the name ${sdk.sdkName} and the type ${sdk.sdkType}")
      return
    }
    table.sdkTableComponent().appendChild(table.importNode(jdk, true))
    target.createParentDirectories().outputStream().use {
      TransformerFactory.newInstance().newTransformer().transform(DOMSource(table), StreamResult(it))
    }
    logOutput("Kept the SDK ${sdk.sdkName} of ${previous.paths.testHome} in the cached context at ${testContext.paths.testHome}")
  }

  /** Logs why the cached context did not get the SDK, so the IDE of the next test looks for the SDK by itself. */
  private fun logKeptNoSdk(sdk: SdkObject, reason: String) {
    logOutput("The cached context at ${testContext.paths.testHome} keeps no SDK ${sdk.sdkName}, because $reason. " +
              "The IDE of the next test looks for the SDK by itself.")
  }

  /**
   * Whether [testContext] was created from this entry.
   *
   * A current test context shares the `system` directory of its cached context, and every cached context has its own.
   * A split context has a second one for the frontend, and a split run holds the frontend context.
   */
  internal fun isSourceOf(testContext: IDETestContext): Boolean = testContext.paths.systemDir in systemDirs()

  /**
   * Deletes the cache of the global workspace model in each `system` directory of this entry. No IDE may run on
   * them during this call.
   *
   * The cache holds the SDK table and the global libraries of the `config` of the test before. The IDE replaces them
   * from its own `config` 5 s after the start, and that removes an SDK that the IDE registered meanwhile.
   */
  @OptIn(ExperimentalPathApi::class)
  internal fun deleteGlobalModelCache() {
    for (systemDir in systemDirs()) {
      systemDir.resolve(GLOBAL_MODEL_CACHE_DIR_NAME).deleteRecursively()
    }
  }

  private fun systemDirs(): List<Path> =
    listOfNotNull(testContext, (testContext as? IDERemDevTestContext)?.frontendIDEContext).map { it.paths.systemDir }

  /**
   * Rewinds the project files to the prepared state. No IDE may run on them during this call.
   *
   * @return whether the restore wrote to the project files. The next IDE then owes a VFS refresh.
   */
  @ApiStatus.Internal
  fun restorePreparedProjectFiles(): Boolean = preparedProjectFiles?.restore() == true

  /** Tells the next IDE over this entry to refresh its VFS for the project files, see [consumeProjectFilesVfsRefresh]. */
  internal fun requestProjectFilesVfsRefresh() {
    projectFilesVfsRefreshPending.set(true)
  }

  internal fun consumeProjectFilesVfsRefresh(): Boolean = projectFilesVfsRefreshPending.getAndSet(false)
}

private const val JDK_TABLE_PATH = "options/jdk.table.xml"

private fun Element.childValue(tagName: String): String? = (getElementsByTagName(tagName).item(0) as? Element)?.getAttribute("value")

private fun Document.jdks(): List<Element> = getElementsByTagName("jdk").let { jdks -> (0 until jdks.length).map { jdks.item(it) as Element } }

private fun Element.isSdk(sdk: SdkObject): Boolean = childValue("name") == sdk.sdkName && childValue("type") == sdk.sdkType

/** The `ProjectJdkTable` component of the table, created if the table has none. */
private fun Document.sdkTableComponent(): Element {
  val components = getElementsByTagName("component")
  (0 until components.length).map { components.item(it) as Element }.firstOrNull { it.getAttribute("name") == "ProjectJdkTable" }?.let { return it }
  val application = documentElement ?: createElement("application").also { appendChild(it) }
  return createElement("component").apply { setAttribute("name", "ProjectJdkTable") }.also { application.appendChild(it) }
}

/** Creates the current test context of one IDE of this cached context: the backend, the frontend, or the monolith. */
@OptIn(ExperimentalPathApi::class)
private fun IDETestContext.copyIntoCurrentTestContext(contextDirName: String): IDETestContext {
  val newContext = IDETestContext(
    paths = createCurrentTestPaths(contextDirName),
    ide = InstalledIdeFromCache(ide, ide.vmOptions.copy()),
    testCase = testCase,
    testName = contextDirName,
    _resolvedProjectHome = _resolvedProjectHome,
    profilerType = profilerType,
    publishers = publishers,
    isReportPublishingEnabled = isReportPublishingEnabled,
    preserveSystemDir = preserveSystemDir,
  ).also {
    it.cleanUpDescendantsOnExit = cleanUpDescendantsOnExit
  }
  // the system directory is shared, so the context owns only its config and its plugins
  listOf(
    paths.configDir to newContext.paths.configDir,
    paths.pluginsDir to newContext.paths.pluginsDir
  ).forEach {
    withRetryOrThrowBlocking("Delete ${it.second}", retries = 11, printFailuresMode = PrintFailuresMode.ONLY_LAST_FAILURE, delay = 1.seconds) {
      it.second.deleteRecursively()
    }
    it.first.copyRecursively(it.second)
  }
  logOutput(
    "Copied the config and the plugins of the cached context at ${paths.testHome} " +
    "to the current test context at ${newContext.paths.testHome}"
  )
  return newContext
}

/**
 * The paths of a current test context, over a test home the contexts of one test class share.
 *
 * Built directly rather than through [IDEDataPaths.createPaths], which clears the test home it is given. The home
 * holds the reporting output of every launch of the class, so the paths must not clear it.
 * [copyIntoCurrentTestContext] replaces `config` and `plugins` from the cached context.
 */
private fun IDETestContext.createCurrentTestPaths(contextDirName: String): IDEDataPaths {
  val currentTestHome = currentTestHome(contextDirName)
  // The IDE gets the system directory of the cached context itself, so the VFS caches, the indexes and the project
  // state serve every current test context. IDE processes against one cached project run one at a time.
  val sharedSystemDir = if (testCase.useInMemoryFileSystem) null else paths.systemDir
  val inMemoryRoot = if (testCase.useInMemoryFileSystem) {
    createInMemoryDirectory("ide-integration-test-$contextDirName")
  }
  else {
    null
  }
  return when (paths) {
    is FrontendIDEDataPaths -> FrontendIDEDataPaths(currentTestHome, inMemoryRoot, sharedSystemDir)
    else -> IDEDataPaths(currentTestHome, inMemoryRoot, sharedSystemDir)
  }
}

private fun IDETestContext.currentTestHome(contextDirName: String): Path {
  val sourceContextRoot = if (testCase.ideInfo.isFrontend) {
    paths.testHome.parent ?: error("Frontend test home has no context root: ${paths.testHome}")
  }
  else {
    paths.testHome
  }
  val currentContextRoot = currentContextRoot(sourceContextRoot, contextDirName)
  return if (testCase.ideInfo.isFrontend) currentContextRoot.resolve(paths.testHome.fileName) else currentContextRoot
}

private fun currentContextRoot(sourceContextRoot: Path, contextDirName: String): Path {
  val cacheRoot = GlobalPaths.instance.localCacheDirectory
  require(sourceContextRoot.startsWith(cacheRoot)) {
    "Reusable IDE current test context must be created from a cached context under $cacheRoot, got $sourceContextRoot"
  }
  val cacheRelativeContextRoot = sourceContextRoot.relativeTo(cacheRoot)
  val productRoot = cacheRelativeContextRoot.parent ?: Path.of("")
  return GlobalPaths.instance.testsDirectory.resolve(productRoot).resolve(contextDirName)
}

/** The value of `GlobalWorkspaceModelCacheImpl.DATA_DIR_NAME`, the directory of the global workspace model cache. */
private const val GLOBAL_MODEL_CACHE_DIR_NAME = "global-model-cache"

private fun IDETestContext.overrideOwnDirectories() {
  if (this is IDERemDevTestContext) {
    frontendIDEContext.overrideOwnDirectories()
  }
  ide.vmOptions.overrideDirectories(paths)
}

/** The IDE of a current test context created from a cached one. It has its own copy of the VM options. */
internal class InstalledIdeFromCache(
  private val delegate: InstalledIde,
  override val vmOptions: VMOptions,
) : InstalledIde by delegate
