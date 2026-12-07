// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PluginDescriptorLoader")
@file:Internal
@file:Suppress("ReplacePutWithAssignment", "UseOptimizedEelFunctions")

package com.intellij.ide.plugins

import com.intellij.idea.AppMode
import com.intellij.openapi.application.ArchivedCompilationContextUtil
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.BuildNumber
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.pluginSystem.parser.impl.PluginDescriptorBuilder
import com.intellij.platform.pluginSystem.parser.impl.XIncludeLoader
import com.intellij.platform.pluginSystem.parser.impl.elements.ModuleVisibilityValue
import com.intellij.platform.pluginSystem.parser.impl.parsePluginXml
import com.intellij.platform.pluginSystem.parser.impl.readBasicDescriptorData
import com.intellij.platform.util.putMoreLikelyPluginJarsFirst
import com.intellij.util.PlatformUtils
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.containers.Java11Shim
import com.intellij.util.io.Decompressor
import com.intellij.util.io.URLUtil
import com.intellij.util.lang.UrlClassLoader
import com.intellij.util.lang.ZipEntryResolverPool
import com.intellij.util.xml.dom.createNonCoalescingXmlStreamReader
import com.intellij.util.xml.dom.createXmlStreamReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.codehaus.stax2.XMLStreamReader2
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Collections
import java.util.StringTokenizer
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.jar.JarInputStream
import java.util.zip.ZipInputStream
import javax.xml.stream.XMLStreamException
import kotlin.io.path.isDirectory

private val LOG: Logger
  get() = PluginManagerCore.logger

@JvmOverloads
fun loadForCoreEnv(pluginRoot: Path, fileName: String, relativeDir: String = PluginManagerCore.META_INF, id: PluginId? = null): PluginMainDescriptor? {
  val pathResolver = PluginXmlPathResolver.DEFAULT_PATH_RESOLVER
  val loadingContext = PluginDescriptorLoadingContext()
  val relativePath = "${relativeDir}${fileName}"
  if (Files.isDirectory(pluginRoot)) {
    return loadDescriptorFromDir(
      dir = pluginRoot,
      loadingContext = loadingContext,
      pool = NonShareableJavaZipFilePool(),
      pathResolver = pathResolver,
      descriptorRelativePath = relativePath,
      isBundled = true,
      isEssential = true,
      id = id,
    )
  }
  else {
    return loadDescriptorFromJar(
      file = pluginRoot,
      loadingContext = loadingContext,
      pool = NonShareableJavaZipFilePool(),
      pathResolver = pathResolver,
      descriptorRelativePath = relativePath,
      isBundled = true,
      isEssential = true,
      id = id,
    )
  }
}

fun loadDescriptorFromDir(
  dir: Path,
  loadingContext: PluginDescriptorLoadingContext,
  pool: ZipEntryResolverPool,
  pathResolver: PathResolver,
  descriptorRelativePath: String = PluginManagerCore.PLUGIN_XML_PATH,
  isBundled: Boolean,
  isEssential: Boolean = false,
  useCoreClassLoader: Boolean = false,
  pluginDir: Path? = null,
  id: PluginId? = null,
): PluginMainDescriptor? {
  try {
    val dataLoader = LocalFsDataLoader(dir)
    val input = Files.readAllBytes(dir.resolve(descriptorRelativePath))
    val descriptor = loadDescriptorFromStream(
      input = input,
      loadingContext = loadingContext,
      pathResolver = pathResolver,
      dataLoader = dataLoader,
      fileOrDir = dir,
      pluginDir = pluginDir,
      isBundled = isBundled,
      useCoreClassLoader = useCoreClassLoader,
      pool = pool,
      id = id,
    )
    descriptor.ownClassPath = Collections.singletonList(dir)
    return descriptor
  }
  catch (_: NoSuchFileException) {
    return null
  }
  catch (e: Throwable) {
    if (isEssential) {
      throw e
    }
    LOG.warn("Cannot load ${dir.resolve(descriptorRelativePath)}", e)
    return null
  }
}

fun loadDescriptorFromJar(
  file: Path,
  loadingContext: PluginDescriptorLoadingContext,
  pool: ZipEntryResolverPool,
  pathResolver: PathResolver,
  descriptorRelativePath: String = PluginManagerCore.PLUGIN_XML_PATH,
  isBundled: Boolean = false,
  isEssential: Boolean = false,
  useCoreClassLoader: Boolean = false,
  pluginDir: Path? = null,
  id: PluginId? = null,
): PluginMainDescriptor? {
  var resolver: ZipEntryResolverPool.EntryResolver? = null
  try {
    resolver = pool.load(file)
    val dataLoader = ImmutableZipFileDataLoader(resolver = resolver, zipPath = file)
    val input = dataLoader.load(path = descriptorRelativePath, pluginDescriptorSourceOnly = true) ?: return null
    val descriptor = loadDescriptorFromStream(
      input = input,
      loadingContext = loadingContext,
      pathResolver = pathResolver,
      dataLoader = dataLoader,
      fileOrDir = file,
      pluginDir = pluginDir,
      isBundled = isBundled,
      useCoreClassLoader = useCoreClassLoader,
      pool = pool,
      id = id,
    )
    descriptor.ownClassPath = Collections.singletonList(descriptor.pluginPath)
    return descriptor
  }
  catch (e: Throwable) {
    if (isEssential) {
      throw if (e is XMLStreamException) RuntimeException("Cannot read $file", e) else e
    }
    loadingContext.reportCannotLoad(file, e)
  }
  finally {
    resolver?.close()
  }
  return null
}

private fun loadDescriptorFromStream(
  input: ByteArray,
  loadingContext: PluginDescriptorLoadingContext,
  pathResolver: PathResolver,
  dataLoader: DataLoader,
  fileOrDir: Path,
  pluginDir: Path?,
  isBundled: Boolean,
  useCoreClassLoader: Boolean,
  pool: ZipEntryResolverPool,
  id: PluginId? = null,
): PluginMainDescriptor {
  val raw = parsePluginXml(input, fileOrDir.toString(), loadingContext.readContext, createXIncludeLoader(pathResolver, dataLoader)).let { builder ->
    loadingContext.patchPlugin(builder)
    if (id != null) {
      builder.id = id.idString
    }
    builder.build()
  }
  val descriptor = PluginMainDescriptor(
    raw = raw,
    pluginPath = pluginDir ?: fileOrDir,
    isBundled = isBundled,
    useCoreClassLoader = useCoreClassLoader,
  )
  loadPluginSubDescriptors(
    descriptor = descriptor,
    pathResolver = pathResolver,
    loadingContext = loadingContext,
    dataLoader = dataLoader,
    pluginDir = pluginDir ?: fileOrDir,
    pool = pool,
  )
  return descriptor
}

@VisibleForTesting
fun loadPluginSubDescriptors(
  descriptor: PluginMainDescriptor,
  pathResolver: PathResolver,
  loadingContext: PluginDescriptorLoadingContext,
  dataLoader: DataLoader,
  pluginDir: Path,
  pool: ZipEntryResolverPool,
) {
  val libDir = pluginDir.resolve("lib").takeIf { Files.isDirectory(it) }
  val modulesDir = libDir?.resolve("modules")?.takeIf { Files.isDirectory(it) }
  for (module in descriptor.content.modules) {
    val subDescriptorFile = module.configFile ?: "${module.moduleId.name}.xml"
    if (module.descriptorContent == null) {
      val moduleDir = if (module.defaultLoadingRule == ModuleLoadingRule.EMBEDDED) libDir else modulesDir
      val jarFile = moduleDir?.resolve("${module.moduleId.name}.jar")
      if (jarFile != null && Files.exists(jarFile)) {
        val subRaw = loadModuleFromSeparateJar(pool = pool, jarFile = jarFile, subDescriptorFile = subDescriptorFile,pathResolver = pathResolver,
                                               loadingContext = loadingContext,
                                               dataLoader = dataLoader)
        val subDescriptor = descriptor.createContentModule(subRaw, subDescriptorFile, module)
        subDescriptor.ownClassPath = Collections.singletonList(jarFile)
        module.assignDescriptor(subDescriptor)
      }
      else {
        val subRaw = pathResolver.resolveModuleFile(readContext = loadingContext.readContext, dataLoader = dataLoader, path = subDescriptorFile)
        val subDescriptor = descriptor.createContentModule(subRaw, subDescriptorFile, module)
        module.assignDescriptor(subDescriptor)
        val customRoots = pathResolver.resolveCustomModuleClassesRoots(module.moduleId)
        if (customRoots.isNotEmpty()) {
          subDescriptor.ownClassPath = customRoots
        }
      }
    }
    else {
      val subRaw = parsePluginXml(createXmlStreamReader(module.descriptorContent), loadingContext.readContext, null)
      val subDescriptor = descriptor.createContentModule(subRaw, subDescriptorFile, module)
      if (subRaw.`package` == null || subRaw.isSeparateJar) {
        subDescriptor.ownClassPath = pathResolver.resolveCustomModuleClassesRoots(module.moduleId)
          .ifEmpty { getDefaultModuleClassPath(pluginDir, module) }
      }
      module.assignDescriptor(subDescriptor)
    }
  }

  loadPluginDependencyDescriptors(descriptor = descriptor, loadingContext = loadingContext, pathResolver = pathResolver, dataLoader = dataLoader)
}

private fun getDefaultModuleClassPath(pluginDir: Path, module: PluginContentDescriptor.ModuleItem): List<Path>? {
  return when (module.defaultLoadingRule) {
    ModuleLoadingRule.EMBEDDED -> null
    ModuleLoadingRule.REQUIRED,
    ModuleLoadingRule.OPTIONAL,
    ModuleLoadingRule.ON_DEMAND -> Collections.singletonList(pluginDir.resolve("lib/modules/${module.moduleId.name}.jar"))
  }
}

@TestOnly
fun loadDescriptorFromFileOrDirInTests(file: Path, loadingContext: PluginDescriptorLoadingContext, isBundled: Boolean): PluginMainDescriptor? {
  return loadDescriptorFromFileOrDir(
    file = file,
    loadingContext = loadingContext,
    pool = NonShareableJavaZipFilePool(),
    isBundled = isBundled,
    isEssential = true,
    isUnitTestMode = true,
  )
}

fun loadDescriptorFromFileOrDir(
  file: Path,
  loadingContext: PluginDescriptorLoadingContext,
  pool: ZipEntryResolverPool,
  pathResolver: PathResolver = PluginXmlPathResolver.DEFAULT_PATH_RESOLVER,
  isBundled: Boolean = false,
  isEssential: Boolean = false,
  useCoreClassLoader: Boolean = false,
  isUnitTestMode: Boolean = false,
): PluginMainDescriptor? {
  return when {
    Files.isDirectory(file) -> {
      loadFromPluginDir(
        dir = file,
        loadingContext = loadingContext,
        pool = pool,
        pathResolver = pathResolver,
        isBundled = isBundled,
        isEssential = isEssential,
        useCoreClassLoader = useCoreClassLoader,
        isUnitTestMode = isUnitTestMode,
      )
    }
    file.toString().endsWith(".jar", ignoreCase = true) -> {
      loadDescriptorFromJar(
        file = file,
        loadingContext = loadingContext,
        pool = pool,
        pathResolver = pathResolver,
        isBundled = isBundled,
        isEssential = isEssential,
        useCoreClassLoader = useCoreClassLoader,
      )
    }
    else -> null
  }
}

/**
 * Tries to load a plugin descriptor from a given directory.
 * Lookup order:
 * * `(./lib/ *.zip or ./lib/ *.jar) / META-INF / plugin.xml`
 * * `./classes/META-INF/plugin.xml`
 * * `./META-INF/plugin.xml`
 * Libraries are sorted by a heuristic
 */
private fun loadFromPluginDir(
  dir: Path,
  loadingContext: PluginDescriptorLoadingContext,
  pool: ZipEntryResolverPool,
  pathResolver: PathResolver = PluginXmlPathResolver.DEFAULT_PATH_RESOLVER,
  isBundled: Boolean = false,
  isEssential: Boolean = false,
  useCoreClassLoader: Boolean = false,
  isUnitTestMode: Boolean = false,
): PluginMainDescriptor? {
  val pluginJarFiles = resolveArchives(dir)
  if (!pluginJarFiles.isNullOrEmpty()) {
    if (pluginJarFiles.size > 1) {
      putMoreLikelyPluginJarsFirst(pluginDirName = dir.fileName.toString(), filesInLibUnderPluginDir = pluginJarFiles)
    }
    val pluginPathResolver = PluginXmlPathResolver(pluginJarFiles = pluginJarFiles, pool = pool)
    for (jarFile in pluginJarFiles) {
      loadDescriptorFromJar(
        file = jarFile,
        loadingContext = loadingContext,
        pool = pool,
        pathResolver = pluginPathResolver,
        isBundled = isBundled,
        isEssential = isEssential,
        useCoreClassLoader = useCoreClassLoader,
        pluginDir = dir,
      )?.let {
        it.ownClassPath = pluginJarFiles
        return it
      }
    }
  }

  // not found, ok, let's check classes (but only for unbundled plugins)
  if (!isBundled || isUnitTestMode) {
    val classDir = dir.resolve("classes")
    sequenceOf(classDir, dir)
      .firstNotNullOfOrNull {
        loadDescriptorFromDir(
          dir = it,
          loadingContext = loadingContext,
          pool = pool,
          pathResolver = pathResolver,
          isBundled = isBundled,
          isEssential = isEssential,
          useCoreClassLoader = useCoreClassLoader,
          pluginDir = dir,
        )
      }?.let {
        if (pluginJarFiles.isNullOrEmpty()) {
          it.ownClassPath = Collections.singletonList(classDir)
        }
        else {
          val classPath = ArrayList<Path>(pluginJarFiles.size + 1)
          classPath.add(classDir)
          classPath.addAll(pluginJarFiles)
          it.ownClassPath = classPath
        }
        return it
      }
  }

  return null
}

/**
 * @return null if `lib` subdirectory does not exist, otherwise a list of paths to archives (.jar or .zip)
 */
private fun resolveArchives(path: Path): MutableList<Path>? {
  try {
    return Files.newDirectoryStream(path.resolve("lib")).use { stream ->
      stream.filterTo(ArrayList()) {
        val path = it.toString()
        path.endsWith(".jar", ignoreCase = true) || path.endsWith(".zip", ignoreCase = true)
      }
    }
  }
  catch (_: NotDirectoryException) {
    return null
  }
  catch (_: NoSuchFileException) {
    return null
  }
}

private fun CoroutineScope.loadDescriptorsFromProperty(loadingContext: PluginDescriptorLoadingContext, pool: ZipEntryResolverPool): Deferred<DiscoveredPluginsList?> {
  val pathProperty = System.getProperty("plugin.path") ?: return CompletableDeferred(value = null)

  // gradle-intellij-plugin heavily depends on this property to have core class loader plugins during tests
  val useCoreClassLoaderForPluginsFromProperty = java.lang.Boolean.getBoolean("idea.use.core.classloader.for.plugin.path")
  val t = StringTokenizer(pathProperty, File.pathSeparatorChar + ",")
  val list = mutableListOf<Deferred<PluginMainDescriptor?>>()
  while (t.hasMoreTokens()) {
    val file = Paths.get(t.nextToken())
    list.add(async(Dispatchers.IO) {
      loadDescriptorFromFileOrDir(file, loadingContext, pool, useCoreClassLoader = useCoreClassLoaderForPluginsFromProperty)
    })
  }
  return async { DiscoveredPluginsList(list.awaitAllNotNull(), PluginsSourceContext.SystemPropertyProvided) }
}

private fun CoroutineScope.loadThirdPartyBundledPluginDescriptors(loadingContext: PluginDescriptorLoadingContext, pool: ZipEntryResolverPool): Deferred<DiscoveredPluginsList?> {
  if (System.getProperty("intellij.platform.allow.third.party.bundled.plugins", "true") != "true") {
    return CompletableDeferred(value = null)
  }
  val thirdPartyBundledPluginsPath = PathManager.getHomeDir().resolve("third-party-plugins")
  if (!Files.exists(thirdPartyBundledPluginsPath)) {
    return CompletableDeferred(value = null)
  }
  return async(Dispatchers.IO) {
    val list = mutableListOf<Deferred<PluginMainDescriptor?>>()
    Files.newDirectoryStream(thirdPartyBundledPluginsPath).forEach { pluginPath ->
      list.add(async(Dispatchers.IO) {
        loadDescriptorFromFileOrDir(pluginPath, loadingContext, pool, isBundled = true)
      })
    }
    return@async DiscoveredPluginsList(list.awaitAllNotNull(), PluginsSourceContext.Bundled)
  }
}

suspend fun loadDescriptors(
  zipPoolDeferred: Deferred<ZipEntryResolverPool>,
  mainClassLoaderDeferred: Deferred<ClassLoader>?,
): PluginsDiscoveryResult {
  val isUnitTestMode = PluginManagerCore.isUnitTestMode
  val isRunningFromSources = PluginManagerCore.isRunningFromSources()
  val isInDevServerMode = AppMode.isRunningFromDevBuild()
  val loadingContext = PluginDescriptorLoadingContext(
    isMissingIncludeIgnored = isUnitTestMode,
    isMissingSubDescriptorIgnored = true,
    checkOptionalConfigFileUniqueness = isUnitTestMode || isRunningFromSources,
  )
  return loadingContext.use {
    loadDescriptors(
      loadingContext = loadingContext,
      isUnitTestMode = isUnitTestMode,
      isInDevServerMode = isInDevServerMode,
      isRunningFromSources = isRunningFromSources,
      zipPoolDeferred = zipPoolDeferred,
      mainClassLoaderDeferred = mainClassLoaderDeferred,
    )
  }
}

internal fun CoroutineScope.scheduleLoading(
  zipPoolDeferred: Deferred<ZipEntryResolverPool>,
  mainClassLoaderDeferred: Deferred<ClassLoader>?,
  logDeferred: Deferred<Logger>?,
): Deferred<PluginSet> {
  val initContext = PluginInitContextFactory.getInstance().createActualContext()
  val resultDeferred = async(CoroutineName("plugin descriptor loading")) {
    loadDescriptors(zipPoolDeferred, mainClassLoaderDeferred)
  }
  val pluginSetDeferred = async {
    val discoveredPlugins = resultDeferred.await()
    val reportingPolicy = PluginLoadingErrorReportingPolicy.forCurrentProduct()
    val pluginSet = PluginManagerCore.initializeAndSetPlugins(
      initContext = initContext,
      discoveredPlugins = discoveredPlugins,
    )
    this@scheduleLoading.launch {
      // logging is not as a part of a plugin set job for performance reasons
      val logger = logDeferred?.await() ?: LOG
      PluginInitializationDiagnosticUtils.logExclusionTree(logger, pluginSet)
      PluginInitializationDiagnosticUtils.logPluginLists(
        logger = logger,
        initContext = initContext,
        plugins = pluginSet.allPlugins,
      )
      PluginInitializationDiagnosticUtils.logMajorPluginLoadingProblems(
        logger = logger,
        pluginSet = pluginSet,
        reportingPolicy = reportingPolicy,
      )
    }
    pluginSet
  }
  return pluginSetDeferred
}

private suspend fun loadDescriptors(
  loadingContext: PluginDescriptorLoadingContext,
  isUnitTestMode: Boolean,
  isInDevServerMode: Boolean,
  isRunningFromSources: Boolean,
  zipPoolDeferred: Deferred<ZipEntryResolverPool>,
  mainClassLoaderDeferred: Deferred<ClassLoader>?,
): PluginsDiscoveryResult {
  val zipPool = zipPoolDeferred.await()
  val mainClassLoader = mainClassLoaderDeferred?.await() ?: PluginManagerCore::class.java.classLoader
  val discoveredPlugins = coroutineScope {
    val pluginsDeferred = ProductLoadingStrategy.strategy.loadPluginDescriptors(
      scope = this,
      loadingContext = loadingContext,
      customPluginDir = PathManager.getPluginsDir(),
      bundledPluginDir = null,
      isUnitTestMode = isUnitTestMode,
      isInDevServerMode = isInDevServerMode,
      isRunningFromSources = isRunningFromSources,
      zipPool = zipPool,
      mainClassLoader = mainClassLoader,
    )
    val thirdPartyBundledPluginsDeferred = loadThirdPartyBundledPluginDescriptors(loadingContext, zipPool)
    val pluginsFromPropertyDeferred = loadDescriptorsFromProperty(loadingContext, zipPool)
    pluginsDeferred.await() + listOfNotNull(thirdPartyBundledPluginsDeferred.await(), pluginsFromPropertyDeferred.await())
  }
  return PluginsDiscoveryResult.build(
    discoveredPluginLists = discoveredPlugins,
    descriptorLoadingErrors = loadingContext.copyDescriptorLoadingErrors(),
  )
}

internal fun CoroutineScope.loadPluginDescriptorsForPathBasedLoader(
  loadingContext: PluginDescriptorLoadingContext,
  isUnitTestMode: Boolean,
  isInDevServerMode: Boolean,
  isRunningFromSources: Boolean,
  mainClassLoader: ClassLoader,
  zipPool: ZipEntryResolverPool,
  customPluginDir: Path,
  bundledPluginDir: Path?,
): Deferred<List<DiscoveredPluginsList>> {
  val platformPrefix = PlatformUtils.getPlatformPrefix()
  val jarFileForModule = createPathBasedProductModuleJarResolver(mainClassLoader)

  if (isUnitTestMode && !isInDevServerMode) {
    return loadPluginDescriptorsInDeprecatedUnitTestMode(
      loadingContext = loadingContext,
      platformPrefix = platformPrefix,
      isRunningFromSources = isRunningFromSources,
      mainClassLoader = mainClassLoader,
      zipPool = zipPool,
      customPluginDir = customPluginDir,
      bundledPluginDir = bundledPluginDir,
      jarFileForModule = jarFileForModule,
    )
  }

  val effectiveBundledPluginDir = bundledPluginDir ?: PathManager.getBundledPluginsDir()
  val bundledPluginClasspathBytes = readBundledPluginClasspath(effectiveBundledPluginDir)

  if (bundledPluginClasspathBytes == null) {
    return deprecatedLoadPluginDescriptorsWithoutDistIndex(
      loadingContext = loadingContext,
      platformPrefix = platformPrefix,
      isRunningFromSources = isRunningFromSources,
      zipPool = zipPool,
      mainClassLoader = mainClassLoader,
      customPluginDir = customPluginDir,
      effectiveBundledPluginDir = effectiveBundledPluginDir,
      jarFileForModule = jarFileForModule,
    )
  }
  else {
    val byteInput = ByteArrayInputStream(bundledPluginClasspathBytes, 1, bundledPluginClasspathBytes.size)
    val input = DataInputStream(byteInput)
    val descriptorSize = input.readInt()
    val descriptorStart = bundledPluginClasspathBytes.size - byteInput.available()
    input.skipBytes(descriptorSize)
    val core = async {
      val isGateway = PlatformUtils.isGateway()
      loadCoreProductPlugin(
        loadingContext = loadingContext,
        pathResolver = ClassPathXmlPathResolver(classLoader = mainClassLoader, isRunningFromSourcesWithoutDevBuild = false),
        useCoreClassLoader = platformPrefix.startsWith("CodeServer") || forceUseCoreClassloader(),
        // GatewayStarter.kt adds JARs from the main IDE to the classpath and runs it with platformPrefix=Gateway.
        // So, there are two plugin.xml files in the product classpath (IDEA's one and Gateway's one - our cache contains product's ones).
        // (Gateway will be removed soon).
        reader = if (isGateway) {
          getResourceReader(path = PluginManagerCore.PLUGIN_XML_PATH, classLoader = mainClassLoader)!!
        }
        else {
          createXmlStreamReader(bytes = bundledPluginClasspathBytes, start = descriptorStart, size = descriptorSize)
        },
        jarFileForModule = jarFileForModule,
        isRunningFromSourcesWithoutDevBuild = false,
        pool = zipPool,
        isDeprecatedLoader = isGateway,
      )
    }
    val custom = loadDescriptorsFromDir(dir = customPluginDir, loadingContext = loadingContext, isBundled = false, pool = zipPool)
    val fromClasspath = loadFromPluginClasspathDescriptor(
      input = input,
      loadingContext = loadingContext,
      zipPool = zipPool,
      bundledPluginDir = effectiveBundledPluginDir,
    )
    return async {
      listOfNotNull(
        DiscoveredPluginsList(listOf(core.await()), PluginsSourceContext.Product),
        custom.await(),
        fromClasspath.await()
      )
    }
  }
}

private fun readBundledPluginClasspath(bundledPluginDir: Path): ByteArray? {
  return try {
    // use only if the format is supported (first byte it is a version)
    Files.readAllBytes(bundledPluginDir.resolve("plugin-classpath.txt")).takeIf { it[0] == 3.toByte() }
  }
  catch (_: NoSuchFileException) {
    null
  }
}

/** Loads the bundled plugins the way the path-based loader does: from `plugin-classpath.txt`, or from a directory scan without it. */
@Internal
fun CoroutineScope.loadBundledPluginDescriptorsForPathBasedLoader(
  loadingContext: PluginDescriptorLoadingContext,
  zipPool: ZipEntryResolverPool,
  bundledPluginDir: Path,
): Deferred<DiscoveredPluginsList> {
  val bundledPluginClasspathBytes = readBundledPluginClasspath(bundledPluginDir)
                                    ?: return loadDescriptorsFromDir(dir = bundledPluginDir, loadingContext = loadingContext, isBundled = true, pool = zipPool)
  val input = DataInputStream(ByteArrayInputStream(bundledPluginClasspathBytes, 1, bundledPluginClasspathBytes.size))
  input.skipBytes(input.readInt())
  return loadFromPluginClasspathDescriptor(input = input, loadingContext = loadingContext, zipPool = zipPool, bundledPluginDir = bundledPluginDir)
}

private fun createPathBasedProductModuleJarResolver(mainClassLoader: ClassLoader): (PluginModuleId, Path) -> Path? {
  if (PlatformUtils.isGateway()) {
    val gatewayModuleJars = collectGatewayProductContentModuleJars()
    return { moduleId, moduleDir ->
      gatewayModuleJars[moduleId.name]
      ?: moduleDir.resolve("${moduleId.name}.jar")
    }
  }
  else {
    return { moduleId, moduleDir -> moduleDir.resolve("${moduleId.name}.jar") }
  }
}

/**
 * 'isDeprecatedLoader' does not handle the case when the 'Core' plugin references a module that is located outside the 'lib' directory.
 * These modules are located in the 'plugins/gateway/lib' directory and need to be specified explicitly.
 *
 * If not used, the default of 'Core' plugin will be used, that may cause the same class being loaded twice.
 */
private fun collectGatewayProductContentModuleJars(): Map<String, Path> {
  val path = System.getProperty("standalone.gateway.modules.classpath") ?: return emptyMap()
  try {
    val modulesFolder = Paths.get(path)
    val modules = Files.newDirectoryStream(modulesFolder).use { stream ->
      stream.filterTo(ArrayList()) {
        it.fileName.toString().endsWith(".jar", ignoreCase = true)
      }
    }
    return modules.associateBy {
      val fileName = it.fileName.toString()
      fileName.substring(0, fileName.length - ".jar".length)
    }
  }
  catch (e: IOException) {
    LOG.warn("Cannot load ${path}", e)
  }
  catch (e: InvalidPathException) {
    LOG.warn("Cannot load ${path}", e)
  }
  return emptyMap()
}

private fun CoroutineScope.loadFromPluginClasspathDescriptor(
  input: DataInputStream,
  loadingContext: PluginDescriptorLoadingContext,
  zipPool: ZipEntryResolverPool,
  bundledPluginDir: Path,
): Deferred<DiscoveredPluginsList> {
  val pluginCount = input.readUnsignedShort()
  val result = ArrayList<Deferred<PluginMainDescriptor?>>(pluginCount)
  repeat(pluginCount) {
    val fileCount = input.readUnsignedShort()
    val pluginDir = bundledPluginDir.resolve(input.readUTF())
    val descriptorSize = input.readInt()
    val pluginDescriptorData = ByteArray(descriptorSize).also { input.read(it) }
    val fileItems = Array(fileCount) {
      val path = input.readUTF()
      FileItem(file = pluginDir.resolve(path), path = path)
    }

    result.add(async {
      try {
        loadPluginDescriptor(
          fileItems = fileItems,
          zipPool = zipPool,
          pluginDescriptorData = pluginDescriptorData,
          loadingContext = loadingContext,
          pluginDir = pluginDir,
        )
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Throwable) {
        PluginManagerCore.logger.warn("Cannot load plugin '$pluginDir' descriptor, files:\n  ${fileItems.joinToString(separator = "\n  ")}", e)
        null
      }
    })
  }
  return async { DiscoveredPluginsList(result.awaitAllNotNull(), PluginsSourceContext.ClassPathProvided) }
}

private data class FileItem(@JvmField val file: Path, @JvmField val path: String)

private fun loadPluginDescriptor(
  fileItems: Array<FileItem>,
  zipPool: ZipEntryResolverPool,
  pluginDescriptorData: ByteArray,
  loadingContext: PluginDescriptorLoadingContext,
  pluginDir: Path,
): PluginMainDescriptor {
  // every entry of `plugin-classpath.txt` is a jar
  val dataLoader = MixedDirAndJarDataLoader(files = fileItems, pool = zipPool, jarOnly = true)
  dataLoader.use {
    return loadPluginDescriptor(
      fileItems = fileItems,
      zipPool = zipPool,
      dataLoader = dataLoader,
      pluginDescriptorData = pluginDescriptorData,
      loadingContext = loadingContext,
      pluginDir = pluginDir
    )
  }
}

private fun loadPluginDescriptor(
  fileItems: Array<FileItem>,
  zipPool: ZipEntryResolverPool,
  dataLoader: MixedDirAndJarDataLoader,
  pluginDescriptorData: ByteArray,
  loadingContext: PluginDescriptorLoadingContext,
  pluginDir: Path,
): PluginMainDescriptor {
  val item = fileItems.first()
  val pluginPathResolver = PluginXmlPathResolver.DEFAULT_PATH_RESOLVER
  val descriptorInput = createNonCoalescingXmlStreamReader(input = pluginDescriptorData, locationSource = item.path)
  val raw = parsePluginXml(descriptorInput, readContext = loadingContext.readContext, xIncludeLoader = createXIncludeLoader(pluginPathResolver, dataLoader)).let {
    loadingContext.patchPlugin(it)
    it.build()
  }
  val descriptor = PluginMainDescriptor(raw = raw, pluginPath = pluginDir, isBundled = true)
  for (module in descriptor.content.modules) {
    var classPath: List<Path>? = null
    val subDescriptorFile = module.configFile ?: "${module.moduleId.name}.xml"
    val subRaw: PluginDescriptorBuilder
    if (module.descriptorContent == null) {
      val input = dataLoader.load(path = subDescriptorFile, pluginDescriptorSourceOnly = true)
      if (input == null) {
        val jarFile = pluginDir.resolve("lib/${if (module.defaultLoadingRule == ModuleLoadingRule.EMBEDDED) "" else "modules/"}${module.moduleId.name}.jar")
        classPath = Collections.singletonList(jarFile)
        subRaw = loadModuleFromSeparateJar(pool = zipPool, jarFile = jarFile, subDescriptorFile = subDescriptorFile,pathResolver = pluginPathResolver,
                                           loadingContext = loadingContext,
                                           dataLoader = dataLoader)
      }
      else {
        subRaw = parsePluginXml(input, null, loadingContext.readContext, createXIncludeLoader(pluginPathResolver, dataLoader))
      }
    }
    else {
      subRaw = try {
        parsePluginXml(createXmlStreamReader(module.descriptorContent), loadingContext.readContext, createXIncludeLoader(pluginPathResolver, dataLoader))
      }
      catch (e: XMLStreamException) {
        throw IllegalArgumentException("Cannot parse module descriptor for $module in $descriptor.", e)
      }
      if (subRaw.`package` == null || subRaw.isSeparateJar) {
        classPath = getDefaultModuleClassPath(pluginDir, module)
      }
    }

    val subDescriptor = descriptor.createContentModule(subBuilder = subRaw, descriptorPath = subDescriptorFile, module = module)
    if (classPath != null) {
      subDescriptor.ownClassPath = classPath
    }
    module.assignDescriptor(subDescriptor)
  }

  loadPluginDependencyDescriptors(descriptor = descriptor, loadingContext = loadingContext, pathResolver = pluginPathResolver, dataLoader = dataLoader)
  descriptor.ownClassPath = fileItems.map { it.file }
  return descriptor
}

private class MixedDirAndJarDataLoader(
  private val files: Array<FileItem>,
  private val pool: ZipEntryResolverPool,
  private val jarOnly: Boolean,
) : DataLoader, Closeable {
  // atomic array because it was marked volatile before
  private val resolvers = AtomicReferenceArray<ZipEntryResolverPool.EntryResolver?>(files.size)

  // loading must return a result for the sub
  override fun isExcludedFromSubSearch(jarFile: Path): Boolean = true

  override val emptyDescriptorIfCannotResolve: Boolean
    get() = true

  override fun load(path: String, pluginDescriptorSourceOnly: Boolean): ByteArray? {
    val effectivePath = if (path[0] == '/') path.substring(1) else path
    for ((index, item) in files.withIndex()) {
      if (jarOnly || item.path.endsWith(".jar")) {
        if (resolvers[index] == null) { // fixme isn't it racy? might leak something
          resolvers[index] = pool.load(item.file)
        }
        val resolver = resolvers[index]!!
        val result = resolver.loadZipEntry(effectivePath)
        if (result != null) {
          return result
        }
      }
      else {
        try {
          return Files.readAllBytes(item.file.resolve(effectivePath))
        }
        catch (_: NoSuchFileException) {
        }
      }
      if (jarOnly && pluginDescriptorSourceOnly) {
        break
      }
    }
    return null
  }

  override fun close() {
    for (index in files.indices) {
      resolvers.getAndSet(index, null)?.close()
    }
  }

  override fun toString(): String = "plugin-classpath.txt based data loader"
}

private fun loadModuleFromSeparateJar(
  pool: ZipEntryResolverPool,
  jarFile: Path,
  subDescriptorFile: String,
  pathResolver: PathResolver,
  loadingContext: PluginDescriptorLoadingContext,
  dataLoader: DataLoader,
): PluginDescriptorBuilder {
  val resolver = pool.load(jarFile)
  try {
    val input = resolver.loadZipEntry(subDescriptorFile) ?: throw IllegalStateException("Module descriptor $subDescriptorFile not found in $jarFile")
    return parsePluginXml(input, jarFile.toString(), loadingContext.readContext, createXIncludeLoader(pathResolver, dataLoader))
  }
  finally {
    (resolver as? Closeable)?.close()
  }
}

// should be the only plugin in lib
fun isProductWithTheOnlyDescriptor(platformPrefix: String): Boolean {
  return platformPrefix == PlatformUtils.IDEA_PREFIX ||
         platformPrefix == PlatformUtils.WEB_PREFIX ||
         platformPrefix == PlatformUtils.DBE_PREFIX ||
         platformPrefix == PlatformUtils.GATEWAY_PREFIX ||
         platformPrefix == "IntelliJServer" ||
         platformPrefix == "CodeServer"
}

internal fun getResourceReader(path: String, classLoader: ClassLoader): XMLStreamReader2? {
  if (classLoader is UrlClassLoader) {
    return createNonCoalescingXmlStreamReader(input = classLoader.getResourceAsBytes(path, false) ?: return null, locationSource = path)
  }
  else {
    return createNonCoalescingXmlStreamReader(input = classLoader.getResourceAsStream(path) ?: return null, locationSource = path)
  }
}

@Internal
@VisibleForTesting
fun loadCoreProductPlugin(
  loadingContext: PluginDescriptorLoadingContext,
  pathResolver: PathResolver,
  useCoreClassLoader: Boolean,
  reader: XMLStreamReader2,
  isRunningFromSourcesWithoutDevBuild: Boolean,
  isDeprecatedLoader: Boolean,
  pool: ZipEntryResolverPool,
  jarFileForModule: (moduleId: PluginModuleId, moduleDir: Path) -> Path?,
): PluginMainDescriptor {
  val dataLoader = object : DataLoader {
    override val emptyDescriptorIfCannotResolve: Boolean
      get() = true

    override fun load(path: String, pluginDescriptorSourceOnly: Boolean) = throw IllegalStateException("must be not called")

    override fun toString() = "product classpath (platformPrefix=${PlatformUtils.getPlatformPrefix()})"
  }
  val xIncludeLoader = pathResolver as? XIncludeLoader ?: createXIncludeLoader(pathResolver, dataLoader)
  val builder = parsePluginXml(reader, loadingContext.readContext, xIncludeLoader)
  loadingContext.patchPlugin(builder)
  val raw = builder.build()
  val libDir = PathManager.getLibDir()
  val descriptor = PluginMainDescriptor(raw = raw, pluginPath = libDir, isBundled = true, useCoreClassLoader = useCoreClassLoader)
  loadContentModuleDescriptors(
    descriptor = descriptor,
    pathResolver = pathResolver,
    moduleDir = libDir,
    jarFileForModule = jarFileForModule,
    loadingContext = loadingContext,
    dataLoader = dataLoader,
    xIncludeLoader = xIncludeLoader,
    isRunningFromSourcesWithoutDevBuild = isRunningFromSourcesWithoutDevBuild,
    pool = pool,
    isDeprecatedLoader = isDeprecatedLoader,
  )
  loadPluginDependencyDescriptors(descriptor = descriptor, loadingContext = loadingContext, pathResolver = pathResolver, dataLoader = dataLoader)
  return descriptor
}

private fun loadContentModuleDescriptors(
  descriptor: PluginMainDescriptor,
  pathResolver: PathResolver,
  moduleDir: Path,
  jarFileForModule: (moduleId: PluginModuleId, moduleDir: Path) -> Path?,
  loadingContext: PluginDescriptorLoadingContext,
  dataLoader: DataLoader,
  xIncludeLoader: XIncludeLoader,
  isRunningFromSourcesWithoutDevBuild: Boolean,
  isDeprecatedLoader: Boolean,
  pool: ZipEntryResolverPool,
) {
  val moduleDirExists = Files.isDirectory(moduleDir)
  for (module in descriptor.content.modules) {
    check(module.configFile == null) {
      "product module must not use `/` notation for module descriptor file (configFile=${module.configFile})"
    }

    val moduleId = module.moduleId
    val subDescriptorFile = "${moduleId.name}.xml"

    val jarFileForModule = jarFileForModule(moduleId, moduleDir)
    if (moduleDirExists &&
        !isRunningFromSourcesWithoutDevBuild &&
        // module-based loader is not supported, descriptorContent maybe null
        (!isDeprecatedLoader || module.descriptorContent != null) &&
        moduleId.name.run {
          startsWith("intellij.") ||
          startsWith("fleet.") ||
          startsWith("language-server.")
        }
    ) {
      if (loadProductModule(
          jarFile = jarFileForModule,
          module = module,
          subDescriptorFile = subDescriptorFile,
          loadingContext = loadingContext,
          xIncludeLoader = xIncludeLoader,
          containerDescriptor = descriptor,
        )) {
        continue
      }
    }

    if (isDeprecatedLoader && jarFileForModule != null && Files.exists(jarFileForModule)) {
      val raw = MixedDirAndJarDataLoader(files = arrayOf(FileItem(jarFileForModule, subDescriptorFile)), pool = pool, jarOnly = !isRunningFromSourcesWithoutDevBuild).use { dataLoader ->
        //this is needed to be able to start the frontend process from sources without 'dev build'
        val data =
          if (isRunningFromSourcesWithoutDevBuild && jarFileForModule.isDirectory()) {
            Files.readAllBytes(jarFileForModule.resolve(subDescriptorFile))
          }
          else {
            pool.load(jarFileForModule).use {
              it.loadZipEntry(subDescriptorFile)
            } ?: error("Failed to load entry '$subDescriptorFile' from jar file '$jarFileForModule'")
          }
        parsePluginXml(
          input = data,
          locationSource = dataLoader.toString(),
          readContext = loadingContext.readContext,
          xIncludeLoader = createXIncludeLoader(pathResolver = PluginXmlPathResolver.DEFAULT_PATH_RESOLVER, dataLoader = dataLoader)
        )
      }

      val subDescriptor = descriptor.createContentModule(subBuilder = raw, descriptorPath = subDescriptorFile, module = module)
      subDescriptor.ownClassPath = listOf(jarFileForModule)
      module.assignDescriptor(subDescriptor)
    }
    else {
      val raw = pathResolver.resolveModuleFile(readContext = loadingContext.readContext, dataLoader = dataLoader, path = subDescriptorFile)
      val subDescriptor = descriptor.createContentModule(subBuilder = raw, descriptorPath = subDescriptorFile, module = module)
      val customModuleClassesRoots = pathResolver.resolveCustomModuleClassesRoots(moduleId)
      if (customModuleClassesRoots.isNotEmpty()) {
        subDescriptor.ownClassPath = customModuleClassesRoots
      }
      module.assignDescriptor(subDescriptor)
    }
  }
}

private fun loadProductModule(
  jarFile: Path?,
  module: PluginContentDescriptor.ModuleItem,
  subDescriptorFile: String,
  loadingContext: PluginDescriptorLoadingContext,
  xIncludeLoader: XIncludeLoader,
  containerDescriptor: PluginMainDescriptor,
): Boolean {
  val moduleRaw: PluginDescriptorBuilder = if (jarFile == null) {
    // do not log - the severity of the error is determined by the loadingStrategy, the default strategy does not return null at all
    PluginDescriptorBuilder.builder().apply {
      visibility = ModuleVisibilityValue.PUBLIC
      // A stub keeps the dependencies of its embedded body, so the product mode exclusion propagates through it.
      val descriptorContent = module.descriptorContent
      if (descriptorContent != null) {
        val reader = createXmlStreamReader(descriptorContent)
        val body = parsePluginXml(input = reader, readContext = loadingContext.readContext, xIncludeLoader = xIncludeLoader)
        for (dependency in body.dependencies) {
          addDependency(dependency)
        }
      }
    }
  }
  else {
    val reader = createXmlStreamReader(requireNotNull(module.descriptorContent) {
      "Product module ${module.moduleId.displayName} descriptor content is not embedded - corrupted distribution " +
      "(jarFile=$jarFile, containerDescriptor=$containerDescriptor, siblings=${containerDescriptor.content.modules.joinToString()})"
    })
    parsePluginXml(input = reader, readContext = loadingContext.readContext, xIncludeLoader = xIncludeLoader)
  }
  val subDescriptor = containerDescriptor.createContentModule(moduleRaw, subDescriptorFile, module)
  subDescriptor.ownClassPath = jarFile?.let { Java11Shim.INSTANCE.listOf(it) } ?: Java11Shim.INSTANCE.listOf()
  module.assignDescriptor(subDescriptor)
  return true
}

@Suppress("UrlHashCode")
internal fun collectPluginFilesInClassPath(loader: ClassLoader): Map<URL, String> {
  val urlToFilename = LinkedHashMap<URL, String>()
  try {
    val enumeration = loader.getResources(PluginManagerCore.PLUGIN_XML_PATH)
    while (enumeration.hasMoreElements()) {
      urlToFilename.put(enumeration.nextElement(), PluginManagerCore.PLUGIN_XML)
    }
  }
  catch (e: IOException) {
    LOG.warn(e)
  }
  return urlToFilename
}

@Throws(IOException::class)
@RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
fun loadDescriptorFromArtifact(file: Path, buildNumber: BuildNumber?): PluginMainDescriptor? {
  val loadingContext = PluginDescriptorLoadingContext(
    getBuildNumberForDefaultDescriptorVersion = { buildNumber ?: PluginManagerCore.buildNumber },
    isMissingSubDescriptorIgnored = true,
  )

  val path = file.toString()
  if (path.endsWith(".jar", ignoreCase = true)) {
    val descriptor = loadDescriptorFromJar(
      file = file,
      loadingContext = loadingContext,
      pool = NonShareableJavaZipFilePool(),
      pathResolver = PluginXmlPathResolver.DEFAULT_PATH_RESOLVER
    )
    if (descriptor != null) {
      return descriptor
    }
  }

  if (!path.endsWith(".zip", ignoreCase = true)) {
    return null
  }

  val outputDir = Files.createTempDirectory("plugin")!!
  try {
    Decompressor.Zip(file)
      .withZipExtensions()
      .extract(outputDir)
    try {
      //org.jetbrains.intellij.build.io.ZipArchiveOutputStream may add __index__ entry to the plugin zip, we need to ignore it here
      val rootDir = NioFiles.list(outputDir).firstOrNull { it.fileName.toString() != "__index__" }
      if (rootDir != null) {
        return NonShareableJavaZipFilePool().use { pool ->
          loadFromPluginDir(dir = rootDir, loadingContext = loadingContext, pool = pool, isUnitTestMode = PluginManagerCore.isUnitTestMode)
        }
      }
    }
    catch (_: NoSuchFileException) {
    }
  }
  finally {
    try {
      NioFiles.deleteRecursively(outputDir)
    }
    catch (e: IOException) {
      LOG.warn("Failed to delete temporary plugin directory: $outputDir", e)
    }
  }

  return null
}

fun loadDescriptor(file: Path, isBundled: Boolean, pathResolver: PathResolver): PluginMainDescriptor? {
  PluginDescriptorLoadingContext().use { loadingContext ->
    return loadDescriptorFromFileOrDir(file = file, loadingContext = loadingContext, pool = NonShareableJavaZipFilePool(), pathResolver = pathResolver, isBundled = isBundled)
  }
}

@Throws(ExecutionException::class, InterruptedException::class, IOException::class)
fun loadDescriptorsFromOtherIde(
  customPluginDir: Path,
  bundledPluginDir: Path?,
  productBuildNumber: BuildNumber?,
): PluginsDiscoveryResult {
  val classLoader = PluginDescriptorLoadingContext::class.java.classLoader
  val pool = NonShareableJavaZipFilePool()
  val loadingContext = PluginDescriptorLoadingContext(
    getBuildNumberForDefaultDescriptorVersion = { productBuildNumber ?: PluginManagerCore.buildNumber },
    isMissingIncludeIgnored = true,
    isMissingSubDescriptorIgnored = true,
  )
  val discoveredPlugins = try {
    @Suppress("RAW_RUN_BLOCKING")
    runBlocking {
      loadPluginDescriptorsForPathBasedLoader(
        loadingContext = loadingContext,
        isUnitTestMode = PluginManagerCore.isUnitTestMode,
        isInDevServerMode = AppMode.isRunningFromDevBuild(),
        isRunningFromSources = PluginManagerCore.isRunningFromSources(),
        mainClassLoader = classLoader,
        zipPool = pool,
        customPluginDir = customPluginDir,
        bundledPluginDir = bundledPluginDir,
      ).await()
    }
  }
  finally {
    loadingContext.close()
    pool.close()
  }
  return PluginsDiscoveryResult.build(
    discoveredPluginLists = discoveredPlugins,
    descriptorLoadingErrors = loadingContext.copyDescriptorLoadingErrors(),
  )
}

suspend fun loadDescriptorsFromCustomPluginDir(customPluginDir: Path, ignoreCompatibility: Boolean = false): DiscoveredPluginsList {
  return PluginDescriptorLoadingContext(isMissingIncludeIgnored = true, isMissingSubDescriptorIgnored = true).use { loadingContext ->
    coroutineScope {
      loadDescriptorsFromDir(
        dir = customPluginDir,
        loadingContext = loadingContext,
        isBundled = ignoreCompatibility, // FIXME
        pool = NonShareableJavaZipFilePool()
      )
    }.await()
  }
}

@TestOnly
@JvmOverloads
fun loadDescriptorsFromClassPathInTest(
  loader: ClassLoader,
  buildNumber: BuildNumber = BuildNumber.fromString("2042.42")!!,
): DiscoveredPluginsList {
  @Suppress("UrlHashCode")
  val urlToFilename = collectPluginFilesInClassPath(loader)
  val zipPool: ZipEntryResolverPool = NonShareableJavaZipFilePool()
  val loadingContext = PluginDescriptorLoadingContext(
    getBuildNumberForDefaultDescriptorVersion = { buildNumber },
  )
  try {
    val pluginsList = @Suppress("RAW_RUN_BLOCKING") runBlocking {
      DiscoveredPluginsList(
        urlToFilename.map { (url, filename) ->
          async(Dispatchers.IO) {
            testOrDeprecatedLoadDescriptorFromResource(
              resource = url,
              filename = filename,
              loadingContext = loadingContext,
              pathResolver = ClassPathXmlPathResolver(classLoader = loader, isRunningFromSourcesWithoutDevBuild = false),
              useCoreClassLoader = true,
              pool = zipPool,
              libDir = null,
            )
          }
        }.awaitAllNotNull(),
        source = PluginsSourceContext.ClassPathProvided
      )
    }
    return pluginsList
  } finally {
    zipPool.close()
    loadingContext.close()
  }
}

// do not use it
fun loadCustomDescriptorsFromDirForImportSettings(scope: CoroutineScope, dir: Path, context: PluginDescriptorLoadingContext): Deferred<DiscoveredPluginsList> {
  return scope.loadDescriptorsFromDir(dir = dir, loadingContext = context, isBundled = false, pool = NonShareableJavaZipFilePool())
}

internal fun CoroutineScope.loadDescriptorsFromDir(
  dir: Path,
  loadingContext: PluginDescriptorLoadingContext,
  isBundled: Boolean,
  pool: ZipEntryResolverPool,
): Deferred<DiscoveredPluginsList> {
  fun buildResult(descriptors: List<PluginMainDescriptor>): DiscoveredPluginsList {
    return DiscoveredPluginsList(descriptors, if (isBundled) PluginsSourceContext.Bundled else PluginsSourceContext.Custom)
  }

  if (!Files.isDirectory(dir)) {
    return CompletableDeferred(buildResult(Collections.emptyList()))
  }
  else {
    val descriptorsDeferred = Files.newDirectoryStream(dir).use { dirStream ->
      dirStream.map { file ->
        async(Dispatchers.IO) {
          loadDescriptorFromFileOrDir(file = file, loadingContext = loadingContext, pool = pool, isBundled = isBundled)
        }
      }
    }
    return async { buildResult(descriptorsDeferred.awaitAllNotNull()) }
  }
}

// filename - plugin.xml or ${platformPrefix}Plugin.xml
internal fun testOrDeprecatedLoadDescriptorFromResource(
  resource: URL,
  filename: String,
  loadingContext: PluginDescriptorLoadingContext,
  pathResolver: ClassPathXmlPathResolver,
  useCoreClassLoader: Boolean,
  pool: ZipEntryResolverPool,
  libDir: Path?,
): PluginMainDescriptor? {
  val file = Paths.get(UrlClassLoader.urlToFilePath(resource.path))
  var closeable: Closeable? = null
  val dataLoader: DataLoader
  val basePath: Path
  try {
    val input: ByteArray
    when {
      URLUtil.FILE_PROTOCOL == resource.protocol -> {
        basePath = file.parent.parent
        dataLoader = LocalFsDataLoader(basePath)
        input = Files.readAllBytes(file)
      }
      URLUtil.JAR_PROTOCOL == resource.protocol -> {
        val resolver = pool.load(file)
        closeable = resolver as? Closeable
        val loader = ImmutableZipFileDataLoader(resolver = resolver, zipPath = file)

        val relevantJarsRoot = ArchivedCompilationContextUtil.archivedCompiledClassesLocation
        if (pathResolver.isRunningFromSourcesWithoutDevBuild || (relevantJarsRoot != null && file.startsWith(relevantJarsRoot))) {
          // support for archived compile outputs (each module in a separate jar)
          basePath = file.parent
          dataLoader = object : DataLoader by loader {
            // should be similar as in LocalFsDataLoader
            override val emptyDescriptorIfCannotResolve: Boolean
              get() = true
          }
        }
        else {
          // a third-party plugin distribution directory on the classpath, e.g. .../community/build/dependencies/build/kotlin/Kotlin/lib/kotlin-plugin.jar
          basePath = file.parent?.takeIf { it.endsWith("lib") }?.parent ?: file
          dataLoader = loader
        }

        input = dataLoader.load("META-INF/$filename", pluginDescriptorSourceOnly = true) ?: return null
      }
      else -> return null
    }

    val raw = parsePluginXml(input, file.toString(), loadingContext.readContext, createXIncludeLoader(pathResolver, dataLoader)).let {
      loadingContext.patchPlugin(it)
      it.build()
    }
    // it is very important to not set `useCoreClassLoader = true` blindly
    // - product modules must use their own class loader if not running from sources
    val descriptor = PluginMainDescriptor(raw = raw, pluginPath = basePath, isBundled = true, useCoreClassLoader = useCoreClassLoader)

    if (libDir == null) {
      val runFromSources = pathResolver.isRunningFromSourcesWithoutDevBuild || PluginManagerCore.isUnitTestMode || forceUseCoreClassloader()
      for (module in descriptor.content.modules) {
        val subDescriptorFile = module.configFile ?: "${module.moduleId.name}.xml"
        val subRaw = pathResolver.resolveModuleFile(loadingContext.readContext, dataLoader, subDescriptorFile)
        val subDescriptor = descriptor.createContentModule(subRaw, subDescriptorFile, module)
        if (runFromSources && subDescriptor.packagePrefix == null) {
          // no package in run from sources - load module from the main classpath
          subDescriptor.ownClassPath = Collections.emptyList()
        }
        module.assignDescriptor(subDescriptor)
      }
    }
    else {
      loadContentModuleDescriptors(
        descriptor = descriptor,
        pathResolver = pathResolver,
        moduleDir = libDir.resolve("modules"),
        jarFileForModule = { moduleId, moduleDir -> ProductLoadingStrategy.strategy.findProductContentModuleClassesRoot(moduleId, moduleDir) },
        loadingContext = loadingContext,
        dataLoader = dataLoader,
        xIncludeLoader = createXIncludeLoader(pathResolver, dataLoader),
        isRunningFromSourcesWithoutDevBuild = pathResolver.isRunningFromSourcesWithoutDevBuild,
        pool = pool,
        isDeprecatedLoader = true,
      )
    }
    loadPluginDependencyDescriptors(descriptor = descriptor, loadingContext = loadingContext, pathResolver = pathResolver, dataLoader = dataLoader)
    return descriptor
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (e: Throwable) {
    LOG.info("Cannot load $resource", e)
    return null
  }
  finally {
    closeable?.close()
  }
}

private fun loadPluginDependencyDescriptors(descriptor: PluginMainDescriptor, loadingContext: PluginDescriptorLoadingContext, pathResolver: PathResolver, dataLoader: DataLoader) {
  loadPluginDependencyDescriptors(descriptor = descriptor, context = loadingContext, pathResolver = pathResolver, dataLoader = dataLoader, visitedFiles = ArrayList(3))
}

private fun loadPluginDependencyDescriptors(
  descriptor: IdeaPluginDescriptorImpl,
  context: PluginDescriptorLoadingContext,
  pathResolver: PathResolver,
  dataLoader: DataLoader,
  visitedFiles: MutableList<String>,
) {
  for (dependency in descriptor.pluginDependencies) {
    // because of https://youtrack.jetbrains.com/issue/IDEA-206274, configFile maybe not only for optional dependencies

    if (dependency.isOptional && dependency.configFile == null) {
      // generate an empty "depends" descriptor; this is needed so that new plugin set resolver can associate the dependency with the sub-descriptor
      val subDescriptor = descriptor.createDependsSubDescriptor(PluginDescriptorBuilder.builder(), "", dependsTargetId = dependency.pluginId)
      dependency.setSubDescriptor(subDescriptor)
      continue
    }

    val configFile = dependency.configFile ?: continue
    if (pathResolver.isFlat && context.checkOptionalConfigShortName(configFile, descriptor)) {
      continue
    }

    var resolveError: Exception? = null
    val raw: PluginDescriptorBuilder? = try {
      pathResolver.resolvePath(readContext = context.readContext, dataLoader = dataLoader, relativePath = configFile)
    }
    catch (e: IOException) {
      resolveError = e
      null
    }

    if (raw == null) {
      val message = "Plugin '${descriptor.name}' (${descriptor.pluginId}) misses optional descriptor '$configFile' ($descriptor)"
      if (context.isMissingSubDescriptorIgnored) {
        LOG.info(message)
        if (resolveError != null) {
          LOG.debug(resolveError)
        }
      }
      else {
        throw RuntimeException(message, resolveError)
      }
      continue
    }

    checkCycle(descriptor, configFile, visitedFiles)
    visitedFiles.add(configFile)
    try {
      val subDescriptor = descriptor.createDependsSubDescriptor(raw, configFile, dependsTargetId = dependency.pluginId)
      loadPluginDependencyDescriptors(descriptor = subDescriptor, context = context, pathResolver = pathResolver, dataLoader = dataLoader, visitedFiles = visitedFiles)
      dependency.setSubDescriptor(subDescriptor)
    }
    finally {
      visitedFiles.removeAt(visitedFiles.lastIndex)
    }
  }
}

private fun checkCycle(descriptor: IdeaPluginDescriptorImpl, configFile: String, visitedFiles: List<String>) {
  var i = 0
  val n = visitedFiles.size
  while (i < n) {
    if (configFile == visitedFiles[i]) {
      val cycle = visitedFiles.subList(i, visitedFiles.size)
      throw RuntimeException("Plugin $descriptor optional descriptors form a cycle: ${java.lang.String.join(", ", cycle)}")
    }
    i++
  }
}

internal fun forceUseCoreClassloader() = java.lang.Boolean.getBoolean("idea.force.use.core.classloader")

/** Unlike [readBasicDescriptorDataFromArtifact], this method loads only basic data (plugin ID, name, etc.) */
@Throws(IOException::class)
@RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
fun readBasicDescriptorDataFromArtifact(file: Path): PluginMainDescriptor? {
  val fileName = file.fileName.toString()
  if (fileName.endsWith(".jar", ignoreCase = true)) {
    Files.newInputStream(file).use { stream ->
      return readDescriptorFromJarStream(stream, file)
    }
  }
  else if (fileName.endsWith(".zip", ignoreCase = true)) {
    ZipInputStream(Files.newInputStream(file)).use { stream ->
      val pattern = Regex("[^/]+/lib/[^/]+\\.jar")
      while (true) {
        val entry = stream.nextEntry ?: break
        if (entry.name.matches(pattern)) {
          val descriptor = readDescriptorFromJarStream(stream, file)
          if (descriptor != null) {
            return descriptor
          }
        }
      }
    }
  }
  return null
}

@Throws(IOException::class)
private fun readDescriptorFromJarStream(input: InputStream, path: Path): PluginMainDescriptor? {
  val stream = JarInputStream(input)
  while (true) {
    val entry = stream.nextJarEntry ?: break
    if (entry.name == PluginManagerCore.PLUGIN_XML_PATH) {
      try {
        val raw = readBasicDescriptorData(stream)
        if (raw != null) {
          return PluginMainDescriptor(raw = raw, pluginPath = path, isBundled = false)
        }
      }
      catch (e: XMLStreamException) {
        throw IOException(e)
      }
    }
  }
  return null
}

/** slightly more optimal than `awaitAll().filterNotNull()` */
private suspend fun <R> List<Deferred<R>>.awaitAllNotNull(): List<R & Any> {
  val result = ArrayList<R & Any>(size)
  for (deferred in this) {
    deferred.await()?.let { result.add(it) }
  }
  return result
}
