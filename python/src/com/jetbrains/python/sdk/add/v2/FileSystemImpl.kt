// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import com.intellij.execution.CommandLineUtil
import com.intellij.execution.target.BrowsableTargetEnvironmentType
import com.intellij.execution.target.TargetBrowserHints
import com.intellij.execution.target.TargetEnvironmentConfiguration
import com.intellij.execution.target.getTargetType
import com.intellij.execution.target.joinTargetPaths
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.FileChooserBuilder
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.ComponentWithBrowseButton
import com.intellij.openapi.ui.TextComponentAccessor
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.UserDataHolder
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.environmentVariables
import com.intellij.platform.eel.fs.getRoots
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.util.annotations.paths.OsPath
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.community.execService.BinOnTarget
import com.intellij.python.community.execService.BinaryToExec
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.UploadConfig
import com.intellij.python.community.execService.execGetStdout
import com.intellij.python.community.execService.python.getLanguageLevelFromVersionStringSafe
import com.intellij.python.community.execService.python.getVersionFromVersionStringSafe
import com.intellij.python.community.execService.python.validatePythonAndGetInfo
import com.intellij.python.community.services.internal.impl.VanillaPythonWithPythonInfoImpl
import com.intellij.python.community.services.shared.VanillaPythonWithPythonInfo
import com.intellij.python.community.services.systemPython.SysPythonRegisterError
import com.intellij.python.community.services.systemPython.SystemPython
import com.intellij.python.community.services.systemPython.SystemPythonService
import com.intellij.python.pytools.backend.PyExecutable
import com.intellij.python.pytools.backend.ToolCommandSpec
import com.intellij.python.pytools.backend.ToolSearchPath
import com.intellij.python.pytools.backend.impl.detectExecutableOnEel
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.python.sdk.backend.NativePythonInterpreter
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.USER_HOME_ENV_REF_PREFIX
import com.intellij.python.sdk.backend.portablePathEnvRef
import com.intellij.python.sdk.backend.portableTargetEnvRef
import com.intellij.python.sdk.backend.resolveTargetHomeEnvRef
import com.intellij.python.sdk.backend.TargetPythonInterpreter
import com.intellij.python.sdk.backend.binaryPathString
import com.intellij.python.sdk.backend.detectPythonEnvironment
import com.intellij.python.sdk.backend.evolution.PyEvoEnvironmentProvider
import com.intellij.python.sdk.backend.flavor
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.sdk.backend.resolvePythonBinary
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.python.venv.sdk.flavors.VirtualEnvSdkFlavor
import com.intellij.util.PathMappingSettings
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.PyToolUIInfo
import com.jetbrains.python.PythonInfo
import com.jetbrains.python.Result
import com.jetbrains.python.debugger.PyEelPathMapper
import com.jetbrains.python.errorProcessing.MessageError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.isSuccess
import com.jetbrains.python.orLogException
import com.jetbrains.python.pathValidation.PlatformAndRoot
import com.jetbrains.python.pathValidation.PlatformAndRoot.Companion.getPlatformAndRoot
import com.jetbrains.python.pathValidation.ValidationRequest
import com.jetbrains.python.pathValidation.validateEmptyDir
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.remote.PyRemotePathMapper
import com.jetbrains.python.run.PythonInterpreterTargetEnvironmentFactory
import com.jetbrains.python.run.parsePathOnEel
import com.jetbrains.python.sdk.BASE_DIR
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.PySdkDataProvider
import com.jetbrains.python.sdk.PySdkSettings
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.sdk.PythonSdkType
import com.jetbrains.python.sdk.ToolProbeResult
import com.jetbrains.python.sdk.createSdk
import com.jetbrains.python.sdk.flavors.PyFlavorAndData
import com.jetbrains.python.sdk.flavors.PyFlavorData
import com.jetbrains.python.sdk.flavors.UnixPythonSdkFlavor
import com.jetbrains.python.sdk.flavors.conda.CondaEnvSdkFlavor
import com.jetbrains.python.sdk.getSdksToInstall
import com.jetbrains.python.sdk.guessLocalFlavorAndData
import com.jetbrains.python.sdk.targetAdditionalData
import com.jetbrains.python.target.PyTargetAwareAdditionalData
import com.jetbrains.python.target.PythonLanguageRuntimeConfiguration
import com.jetbrains.python.target.ui.TargetPanelExtension
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.awt.event.ActionListener
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JTextField
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isExecutable
import kotlin.io.path.listDirectoryEntries


private val LOG: Logger = fileLogger()

/** [venvName] is the name of the environment directory, see [FileSystem.getVenvName]. */
internal class VenvAlreadyExistsError<P : PathHolder>(
  val detectedSelectableInterpreter: DetectedSelectableInterpreter<P>,
  val venvName: String?,
) : MessageError(message("python.add.sdk.already.contains.python.with.version", detectedSelectableInterpreter.pythonInfo.languageLevel))

data class EelFileSystem(
  val eelApi: EelApi,
) : FileSystemWithEel {
  override val isBrowsable: Boolean = true
  override val isReadOnly: Boolean = false
  override val isLocal: Boolean = eelApi == localEel
  override val toolPathCanBePersisted: Boolean = isLocal
  override val userReadableName: @NonNls String = eelApi.descriptor.name
  override val platformAndRoot: PlatformAndRoot = eelApi.getPlatformAndRoot()
  override val eelOrTarget: EelOrTarget.IsEel = EelOrTarget.IsEel(eelApi.descriptor)

  @RequiresEdt
  override fun createBrowseFolderListener(
    textField: TextFieldWithBrowseButton,
    descriptor: FileChooserDescriptor,
    fieldAccessor: TextComponentAccessor<JTextField>,
    targetHints: TargetBrowserHints,
    title: String,
  ): ActionListener = ActionListener { event ->
    // The roots are read on a click, not when the form is built: a form that is never browsed does no VFS lookup.
    val browseDescriptor = runWithModalProgressBlocking(
      owner = ModalTaskOwner.component(textField),
      title = message("sdk.create.custom.browse.roots.progress")
    ) {
      descriptor.withEelRoots()
    }
    ComponentWithBrowseButton.BrowseFolderActionListener(textField, null, browseDescriptor, fieldAccessor).actionPerformed(event)
  }

  @RequiresBackgroundThread
  override fun createMapper(
    project: Project,
    console: PathMappingSettings,
    sdk: Sdk,
  ): PyRemotePathMapper = PyEelPathMapper(eelApi.descriptor)

  /**
   * Limits the chooser to the roots of the file system of this eel, see [getRoots].
   * The chooser does not show a root that the VFS cannot find.
   */
  private suspend fun FileChooserDescriptor.withEelRoots(): FileChooserDescriptor =
    withContext(Dispatchers.IO) {
      val roots = eelApi.fs.getRoots().map { it.asNioPath() }
      val vfs = LocalFileSystem.getInstance()
      withRoots(roots.mapNotNull { vfs.findFileByNioFile(it) ?: vfs.refreshAndFindFileByNioFile(it) })
    }

  override fun getBinaryToExec(path: PathHolder.Eel, workingDir: Path?): BinaryToExec {
    // Only an absolute path names a directory on the eel. A relative one would resolve against the current directory
    // of the IDE process, so it is dropped. A caller with no work directory must pass null.
    val eelWorkingDir = workingDir?.let {
      if (it.isAbsolute) {
        it.asEelPath()
      }
      else {
        LOG.warn("Dropped the relative work directory '$it' of ${path.toStringPossiblyMRFS()}")
        null
      }
    }
    return BinOnEel(path.path, eelWorkingDir)
  }

  @RequiresEdt
  override fun <T> configureFileBrowseEditor(
    fieldAccessor: TextComponentAccessor<ComboBox<T>>,
    comboBox: ComboBox<T>,
    browseTitle: @Nls String,
    parentComponent: JComponent,
    initialDir: Path?,
  ) {
    val [startDir, roots] = runWithModalProgressBlocking(
      owner = ModalTaskOwner.component(parentComponent),
      title = message("sdk.create.custom.browse.roots.progress")
    ) {
      withContext(Dispatchers.IO) {
        findBrowseStartDir(initialDir) to eelApi.fs.getRoots().map { it.asNioPath() }
      }
    }

    val path = FileChooserBuilder(PythonSdkType.getInstance().homeChooserDescriptor)
      .withTitle(browseTitle)
      .withPathRoots(roots)
      .chooseFile(null, startDir, parentComponent)
    if (path != null) {
      fieldAccessor.setText(comboBox, path.toString())
    }
  }

  /**
   * The directory where the chooser of [configureFileBrowseEditor] opens: [initialDir] when it exists on this eel,
   * else the home directory of the user. A directory of another eel is not used.
   */
  @RequiresBackgroundThread
  internal fun findBrowseStartDir(initialDir: Path?): Path {
    val dirOnThisEel = initialDir?.takeIf { it.getEelDescriptor().equalsMayBeUsingMachine(eelApi.descriptor) }
    return dirOnThisEel?.takeIf { it.isDirectory() } ?: eelApi.userInfo.home.asNioPath()
  }

  override suspend fun setupSdk(
    moduleOrProject: ModuleOrProject,
    pythonBinaryPath: PathHolder.Eel,
    sdkAdditionalData: PythonSdkAdditionalData,
    targetPanelExtension: TargetPanelExtension?,
    suggestedSdkName: String?,
  ): PyResult<PythonInterpreter> {
    require(sdkAdditionalData.hasValidWorkingDirectory()) { "Python SDK working directory must be initialized before setup" }
    return createSdk(moduleOrProject, pythonBinaryPath, sdkAdditionalData, suggestedSdkName)
  }

  override suspend fun getExistingSelectableInterpreters(
    project: Project?,
    projectPathPrefix: Path,
  ): List<ExistingSelectableInterpreter<PathHolder.Eel>> = withContext(Dispatchers.IO) {
    if (!isLocal || project == null) return@withContext emptyList()

    PythonInterpreterRegistry.getInstance(project).allInterpreters().mapNotNull { interpreter ->
      val native = when (interpreter) {
        is NativePythonInterpreter -> interpreter
        is TargetPythonInterpreter -> return@mapNotNull null
      }
      val flavor = native.flavor
      if (flavor is CondaEnvSdkFlavor || !native.ownerDir.startsWith(projectPathPrefix)) return@mapNotNull null
      val languageLevel = native.getPythonInfo().successOrNull?.languageLevel ?: return@mapNotNull null
      ExistingSelectableInterpreter(wrapSdk(native), PythonInfo(languageLevel), isSystemWide = flavor !is VirtualEnvSdkFlavor)
    }
  }

  override fun parsePath(raw: String): PyResult<PathHolder.Eel> {
    val path = parsePathOnEel(raw, eelDescriptor) ?: return PyResult.localizedError(PySdkBundle.message("path.validation.invalid", raw))
    return PyResult.success(PathHolder.Eel(path))
  }

  override suspend fun validateExecutable(path: PathHolder.Eel): PyResult<Unit> {
    return when {
      !path.path.exists() -> PyResult.localizedError(message("sdk.create.not.executable.does.not.exist.error"))
      path.path.isDirectory() -> PyResult.localizedError(message("sdk.create.executable.directory.error"))
      !path.path.isExecutable() -> PyResult.localizedError(message("sdk.create.binary.not.executable"))
      else -> PyResult.success(Unit)
    }
  }

  override suspend fun fileExists(path: PathHolder.Eel): Boolean = path.path.exists()

  override suspend fun probeFileExists(path: PathHolder.Eel): PyResult<Boolean> =
    withContext(Dispatchers.IO) { PyResult.success(fileExists(path)) }

  override suspend fun directoryExists(path: PathHolder.Eel): Boolean = withContext(Dispatchers.IO) { path.path.isDirectory() }

  override fun resolveChild(dir: PathHolder.Eel, name: String): PathHolder.Eel = PathHolder.Eel(dir.path.resolve(name))

  override suspend fun validateVenv(homePath: PathHolder.Eel): PyResult<Unit> = withContext(Dispatchers.IO) {
    val validationResult = when {
      !homePath.path.isAbsolute -> PyResult.localizedError(message("python.sdk.new.error.no.absolute"))
      homePath.path.exists() -> {
        val pythonBinaryPath = homePath.path.resolvePythonBinary()?.let { PathHolder.Eel(it) }
        val existingPython = pythonBinaryPath?.let { getSystemPythonFromSelection(it, requireSystemPython = false) }?.successOrNull
        if (existingPython == null) {
          PyResult.localizedError(message("sdk.create.custom.venv.folder.not.empty"))
        }
        else {
          PyResult.failure(VenvAlreadyExistsError(existingPython, getVenvName(existingPython.homePath)))
        }
      }
      else -> PyResult.success(Unit)
    }

    validationResult
  }

  override suspend fun suggestVenv(projectPath: Path): PyResult<PathHolder.Eel> = withContext(Dispatchers.IO) {
    val preferedFilePath = PySdkSettings.instance.getPreferredVirtualEnvBasePath(projectPath.toString())
    val suggestedVirtualEnvPath = FileUtil.toSystemDependentName(preferedFilePath)
    parsePath(suggestedVirtualEnvPath)
  }

  override suspend fun getSystemPythonFromSelection(
    pathToPython: PathHolder.Eel,
    requireSystemPython: Boolean,
  ): PyResult<DetectedSelectableInterpreter<PathHolder.Eel>> {
    val sysPythonValidationInfo = SystemPythonService().registerSystemPython(pathToPython.path)
    val (vanillaPython, isSystem) = when (sysPythonValidationInfo) {
      is Result.Failure -> {
        if (requireSystemPython) {
          // Not a system python, error
          return Result.failure(sysPythonValidationInfo.error.asPyError)
        }
        else {
          when (val r = sysPythonValidationInfo.error) {
            // Not a system python, but we are ok with it
            is SysPythonRegisterError.NotASystemPython -> Pair(r.notSystemPython, false)
            // Not a python at all
            is SysPythonRegisterError.PythonIsBroken -> {
              return Result.failure(r.asPyError)
            }
          }
        }
      }
      // Perfectly valid system python
      is Result.Success -> Pair(sysPythonValidationInfo.result, true)
    }
    val interpreter = DetectedSelectableInterpreter(
      homePath = PathHolder.Eel(vanillaPython.pythonBinary),
      pythonInfo = vanillaPython.pythonInfo,
      isBase = isSystem
    )

    return PyResult.success(interpreter)
  }

  override suspend fun wrapSdk(pythonInterpreter: PythonInterpreter): PythonInterpreterWrapper<PathHolder.Eel> =
    withContext(Dispatchers.IO) {
      val adjustedHomePath = PythonSdkType.getInstance().adjustSelectedSdkHome(pythonInterpreter.binaryPathString)
      PythonInterpreterWrapper(pythonInterpreter, PathHolder.Eel(Path.of(adjustedHomePath)))
    }

  override suspend fun detectSelectableVenv(projectPathPrefix: Path): List<DetectedSelectableInterpreter<PathHolder.Eel>> {
    // Venvs are not detected manually, but must migrate to VenvService or so
    val context: UserDataHolder = UserDataHolderBase()
    context.putUserData(BASE_DIR, projectPathPrefix)
    val pythonBinaries = VirtualEnvSdkFlavor.getInstance().suggestLocalHomePaths(null, context)
      .filter { it.getEelDescriptor().equalsMayBeUsingMachine(this.eelDescriptor) }
    val suggestedPythonBinaries = VanillaPythonWithPythonInfoImpl.createByPythonBinaries(pythonBinaries)

    val venvs: List<VanillaPythonWithPythonInfo> = suggestedPythonBinaries.mapNotNull { (venv, r) ->
      when (r) {
        is Result.Failure -> {
          fileLogger().warn("Skipping $venv : ${r.error}")
          null
        }
        is Result.Success -> r.result
      }
    }

    // System (base) pythons
    val system: List<SystemPython> = SystemPythonService().findSystemPythons(eelApi)

    // Python + isBase. Both: system and venv.
    val detected = run {
      venvs.map { Triple(it, false, null) } +
      system.map { Triple(it, true, it.ui) }
    }.map { (python, base, ui) ->
      DetectedSelectableInterpreter(
        homePath = PathHolder.Eel(python.pythonBinary),
        pythonInfo = python.pythonInfo,
        isBase = base,
        ui = ui
      )
    }.sorted()

    return detected
  }

  override fun preferredInterpreterBasePath(): PathHolder.Eel? = when (eelApi) {
    localEel -> {
      PySdkSettings.instance.preferredVirtualEnvBaseSdk?.let {
        PathHolder.Eel(Path.of(it))
      }
    }
    else -> null
  }

  override fun resolvePythonBinary(pythonHome: PathHolder.Eel): PathHolder.Eel? {
    return pythonHome.path.resolvePythonBinary()?.let { PathHolder.Eel(it) }
  }

  override fun resolvePythonHome(pythonHomeOrBinary: PathHolder.Eel): PathHolder.Eel =
    PathHolder.Eel(VirtualEnvReader().resolvePythonHomeFromBinaryOrDir(pythonHomeOrBinary.path))

  override fun getVenvName(pythonHome: PathHolder.Eel): String? {
    return resolvePythonBinary(pythonHome)?.let { VirtualEnvReader().getVenvName(it.path) }
  }

  override suspend fun getHomePath(): PathHolder.Eel = PathHolder.Eel(eelApi.userInfo.home.asNioPath())

  override fun normalizePathToRemote(path: PathHolder.Eel): PathHolder.Eel = path

  override suspend fun detectEnvironments(
    workingDir: Path,
    uiInfoGetter: (PathHolder.Eel) -> PyToolUIInfo?,
  ): List<DetectedSelectableInterpreter<PathHolder.Eel>> {
    if (workingDir.getEelDescriptor().toEelApi() != eelApi) return emptyList()

    return withContext(Dispatchers.IO) {
      workingDir.listDirectoryEntries().filter { it.isDirectory() }.mapNotNull { possibleVenvHome ->
        val pythonBinary = resolvePythonBinary(PathHolder.Eel(possibleVenvHome)) ?: return@mapNotNull null
        val pythonInfo = pythonBinary.path.detectPythonEnvironment().successOrNull?.getPythonInfo()?.successOrNull
                         ?: return@mapNotNull null
        val ui = uiInfoGetter(pythonBinary)
        DetectedSelectableInterpreter(pythonBinary, pythonInfo, false, ui)
      }
    }
  }

  override suspend fun detectTool(
    toolSpec: ToolCommandSpec,
    filter: (PathHolder.Eel) -> Boolean,
  ): PathHolder.Eel? =
    detectExecutableOnEel(eelApi, toolSpec) { filter(PathHolder.Eel(it)) }?.let { PathHolder.Eel(it) }

  override suspend fun probeTools(
    toolSpecs: List<ToolCommandSpec>,
  ): PyResult<Map<String, ToolProbeResult<PathHolder.Eel>>> = withContext(Dispatchers.IO) {
    val result = linkedMapOf<String, ToolProbeResult<PathHolder.Eel>>()
    for (toolSpec in toolSpecs) {
      val path = detectTool(toolSpec) ?: continue
      val versionOutput = ExecService().execGetStdout(getBinaryToExec(path), Args("--version")).successOrNull
      result[toolSpec.toolName] = ToolProbeResult(path, versionOutput)
    }
    PyResult.success(result)
  }

  override suspend fun getFullPath(prefixEnvVar: String, pathComponents: List<String>): PathHolder.Eel? {
    val prefix = try {
      eelApi.exec.environmentVariables().eelIt().await()[prefixEnvVar] ?: return null
    }
    catch (e: EelExecApi.EnvironmentVariablesException) {
      LOG.warn("Cannot get environment variables from eel", e)
      return null
    }

    val prefixResolvedPath = parsePath(prefix).successOrNull ?: return null
    return PathHolder.Eel(pathComponents.fold(prefixResolvedPath.path, Path::resolve))
  }

  override suspend fun getFullPathFromHome(pathComponents: List<String>): PathHolder.Eel {
    val home = eelApi.userInfo.home.asNioPath()
    return PathHolder.Eel(pathComponents.fold(home, Path::resolve))
  }

  override fun persistCustomToolPath(pathHolder: PathHolder.Eel, executable: PyExecutable) {
    executable.setCustomExecutablePath(eelDescriptor, pathHolder.path)
  }

  override suspend fun flavorAndDataOf(pythonBinary: PathHolder.Eel): PyFlavorAndData<*, *> = guessLocalFlavorAndData(pythonBinary.path)

  override suspend fun resolveEnvRef(projectDir: Path, envRef: PyEnvRef): PathHolder.Eel? = withContext(Dispatchers.IO) {
    val text = envRef.value
    val path = if (text.startsWith(USER_HOME_ENV_REF_PREFIX)) userHome.resolve(text.removePrefix(USER_HOME_ENV_REF_PREFIX))
    else text.toNioPathOrNull() ?: return@withContext null
    // A relative env ref and an absolute directory name the root of an environment, an absolute file names its binary.
    val absolute = path.takeIf { it.isAbsolute }?.normalize()
    val binary = when {
      absolute == null -> projectDir.resolve(path).normalize().resolvePythonBinary()
      absolute.isDirectory() -> absolute.resolvePythonBinary()
      else -> absolute
    }
    binary?.let { PathHolder.Eel(it) }
  }

  override suspend fun portableEnvRef(projectDir: Path, envRef: PyEnvRef): PyEnvRef = withContext(Dispatchers.IO) {
    val path = envRef.value.toNioPathOrNull()
    // Any other relative path is inside the project, so it is portable.
    if (path == null || !path.isAbsolute && !path.startsWith("..")) return@withContext envRef
    val base = projectDir.normalize()
    portablePathEnvRef(base.resolve(path).normalize(), base, userHome)
  }

  private val userHome: Path get() = eelApi.userInfo.home.asNioPath()

  override suspend fun sdkHomeAndData(
    pyProject: PyProject,
    ref: PyInterpreterRef,
    knownBinary: PathHolder.Eel?,
  ): PyResult<Pair<String, PythonSdkAdditionalData>> {
    val pythonBinary = knownBinary ?: evoProviderOf(ref).getOr { return it }.pythonBinaryOf(pyProject, ref.envRef, this).getOr { return it }
    val data = sdkProviderOf(ref).getOr { return it }.sdkDataOf(pyProject, ref.envRef, pythonBinary, this)
    // The SDK home path is the path of the VFS file, so it matches what the SDK table holds for the same binary.
    val file = withContext(Dispatchers.IO) { VirtualFileManager.getInstance().refreshAndFindFileByNioPath(pythonBinary.path) }
               ?: return PyResult.localizedError(PySdkBundle.message("evolution.error.env.not.found", pythonBinary.path.toString()))
    return PyResult.success(file.path to data)
  }

  override suspend fun resolveInWorkingDir(workingDir: Path, dirName: String): PathHolder.Eel {
    return PathHolder.Eel(workingDir.resolve(dirName))
  }
}

private const val FILE_EXISTS = "file-exists"
private const val FILE_MISSING = "file-missing"

/**
 * A [FileSystem] on a legacy target (see [TargetEnvironmentConfiguration]).
 *
 * Do not check if a [FileSystem] is a [TargetFileSystem]. Use [FileSystem.eelOrTarget].
 */
internal data class TargetFileSystem(
  private val targetEnvironmentConfiguration: TargetEnvironmentConfiguration,
  private val pythonLanguageRuntimeConfiguration: PythonLanguageRuntimeConfiguration,
  private val targetProbeWorkingDirectory: Path? = null,
) : FileSystem<PathHolder.Target> {
  override val eelOrTarget: EelOrTarget.IsTarget = EelOrTarget.IsTarget(targetEnvironmentConfiguration)

  override suspend fun getExistingSelectableInterpreters(project: Project?, projectPathPrefix: Path): List<ExistingSelectableInterpreter<PathHolder.Target>> =
    emptyList()

  @RequiresBackgroundThread
  override fun createMapper(
    project: Project,
    console: PathMappingSettings,
    sdk: Sdk,
    // Target SDK has this data
  ): PyRemotePathMapper = createTargetPathMapperImpl(project, console, sdk.targetAdditionalData!!)

  override fun createBrowseFolderListener(
    textField: TextFieldWithBrowseButton,
    descriptor: FileChooserDescriptor,
    fieldAccessor: TextComponentAccessor<JTextField>,
    targetHints: TargetBrowserHints,
    title: String,
  ): ActionListener? {
    val targetType = targetEnvironmentConfiguration.getTargetType()
    return if (targetType is BrowsableTargetEnvironmentType) {
      targetType.createBrowser(
        ProjectManager.getInstance().defaultProject,
        title,
        fieldAccessor,
        textField.textField,
        { targetEnvironmentConfiguration },
        targetHints
      )
    }
    else {
      null
    }
  }

  override val isReadOnly: Boolean
    get() = !PythonInterpreterTargetEnvironmentFactory.isMutable(targetEnvironmentConfiguration)
  override val isBrowsable: Boolean
    get() = targetEnvironmentConfiguration.getTargetType() is BrowsableTargetEnvironmentType
  override val isLocal: Boolean = false
  override val toolPathCanBePersisted: Boolean = false
  override val userReadableName: @NonNls String = targetEnvironmentConfiguration.displayName
  override val platformAndRoot: PlatformAndRoot = targetEnvironmentConfiguration.getPlatformAndRoot()

  private val systemPythonCache = mutableMapOf<PathHolder.Target, CachedSystemPython>()
  private lateinit var shellImpl: String
  private lateinit var home: PathHolder.Target
  private val toolProbeCache = ToolProbeCache<ToolCommandSpec, ToolProbeResult<PathHolder.Target>>()
  private val targetUserInfoLock = Mutex()
  private var detectedEnvironments: List<TargetEnvironmentProbe>? = null

  override fun parsePath(raw: @OsPath String): PyResult<PathHolder.Target> {
    return PyResult.success(PathHolder.Target(raw))
  }

  @RequiresEdt
  override fun <T> configureFileBrowseEditor(
    fieldAccessor: TextComponentAccessor<ComboBox<T>>,
    comboBox: ComboBox<T>,
    browseTitle: @Nls String,
    parentComponent: JComponent,
    initialDir: Path?,
  ) {
    val targetType = targetEnvironmentConfiguration.getTargetType()
    if (targetType is BrowsableTargetEnvironmentType) {
      val descriptor =
        FileChooserDescriptorFactory.singleFileOrDir().withTitle(browseTitle)
      val hints = TargetBrowserHints(showLocalFsInBrowser = true, descriptor)

      val actionListener = targetType.createBrowser(
        ProjectManager.getInstance().defaultProject,
        descriptor.title,
        fieldAccessor,
        comboBox,
        { targetEnvironmentConfiguration },
        hints
      )
      actionListener.actionPerformed(null)
    }
    else {
      val dialog = ManualPathEntryDialog(browseTitle, parentComponent.width, targetEnvironmentConfiguration)
      if (dialog.showAndGet()) {
        fieldAccessor.setText(comboBox, dialog.path)
      }
    }
  }

  override suspend fun setupSdk(
    moduleOrProject: ModuleOrProject,
    pythonBinaryPath: PathHolder.Target,
    sdkAdditionalData: PythonSdkAdditionalData,
    targetPanelExtension: TargetPanelExtension?,
    suggestedSdkName: String?,
  ): PyResult<PythonInterpreter> {
    require(sdkAdditionalData.hasValidWorkingDirectory()) { "Python SDK working directory must be initialized before setup" }
    val languageLevel = getBinaryToExec(pythonBinaryPath).validatePythonAndGetInfo().getOr { return it }.languageLevel

    val (additionalData, customSdkSuggestedName) = run {
      val data = PyTargetAwareAdditionalData(sdkAdditionalData, targetEnvironmentConfiguration).also {
        it.interpreterPath = pythonBinaryPath.toStringOnRemoteMachine()
        it.targetEnvironmentConfiguration = targetEnvironmentConfiguration
      }
      targetPanelExtension?.let {
        it.applyToTargetConfiguration()
        it.applyToAdditionalData(data)
      }
      val name =
        PythonInterpreterTargetEnvironmentFactory.findDefaultSdkName(moduleOrProject.project, data, languageLevel.toPythonVersion())
      data to name
    }

    return createSdk(
      moduleOrProject,
      pythonBinaryPath,
      additionalData,
      suggestedSdkName ?: customSdkSuggestedName
    )
  }

  /**
   * Currently, we don't validate the executable on target because there is no API to check its type on target.
   */
  override suspend fun validateExecutable(path: PathHolder.Target): PyResult<Unit> =
    if (fileExists(path)) {
      PyResult.success(Unit)
    }
    else PyResult.localizedError(message("sdk.create.not.executable.does.not.exist.error"))

  override suspend fun fileExists(path: PathHolder.Target): Boolean {
    return executeCommand("test -f ${path.pathString}").isSuccess
  }

  override suspend fun probeFileExists(path: PathHolder.Target): PyResult<Boolean> {
    // The answer is the output, not the exit code: a lost connection can also give exit code 1.
    val quoted = CommandLineUtil.posixQuote(path.pathString)
    val output = executeCommand("if test -f $quoted; then echo $FILE_EXISTS; else echo $FILE_MISSING; fi").getOr { return it }
    // A login shell can print its own lines before the answer.
    return when (output.trim().lines().last()) {
      FILE_EXISTS -> PyResult.success(true)
      FILE_MISSING -> PyResult.success(false)
      else -> PyResult.localizedError(PySdkBundle.message("python.sdk.target.no.answer", userReadableName))
    }
  }

  override suspend fun directoryExists(path: PathHolder.Target): Boolean = executeCommand("test -d ${path.pathString}").isSuccess

  /** A target is always Unix, see [platformAndRoot]. */
  override fun resolveChild(dir: PathHolder.Target, name: String): PathHolder.Target =
    PathHolder.Target("${dir.pathString.trimEnd('/')}/$name")

  override suspend fun validateVenv(homePath: PathHolder.Target): PyResult<Unit> = withContext(Dispatchers.IO) {
    val pythonBinaryPath = resolvePythonBinary(homePath)

    val existingPython = getSystemPythonFromSelection(pythonBinaryPath, requireSystemPython = false).successOrNull
    val validationResult = if (existingPython == null) {
      val validationInfo = validateEmptyDir(
        ValidationRequest(
          path = homePath.pathString,
          fieldIsEmpty = PySdkBundle.message("python.venv.location.field.empty"),
          platformAndRoot = targetEnvironmentConfiguration.getPlatformAndRoot()
        ),
        notADirectory = PySdkBundle.message("python.venv.location.field.not.directory"),
        directoryNotEmpty = PySdkBundle.message("python.venv.location.directory.not.empty")
      )
      if (validationInfo != null) {
        PyResult.failure(ValidationInfoError(validationInfo))
      }
      else {
        PyResult.success(Unit)
      }
    }
    else {
      PyResult.failure(VenvAlreadyExistsError(existingPython, getVenvName(existingPython.homePath)))
    }

    validationResult
  }

  override suspend fun suggestVenv(projectPath: Path): PyResult<PathHolder.Target> = withContext(Dispatchers.IO) {
    val homePathString = when {
      projectPath.toString().isEmpty() -> pythonLanguageRuntimeConfiguration.userHome
      else -> joinTargetPaths(pythonLanguageRuntimeConfiguration.userHome, VirtualEnvReader.DEFAULT_VIRTUALENVS_DIR,
                              projectPath.fileName.toString(), fileSeparator = '/')
    }

    PyResult.success(PathHolder.Target(homePathString))
  }

  private suspend fun getOrValidateSystemPython(pathToPython: PathHolder.Target): PyResult<CachedSystemPython> {
    getCachedSystemPython(pathToPython)?.let { return PyResult.success(it) }

    val pythonBinaryToExec = getBinaryToExec(pathToPython)
    val pythonInfo = pythonBinaryToExec.validatePythonAndGetInfo().getOr {
      return it
    }

    val detectedPython = CachedSystemPython.Executable(createSystemPython(pathToPython, pythonInfo))
    return PyResult.success(cacheSystemPython(pathToPython, detectedPython))
  }

  private fun createSystemPython(
    pathToPython: PathHolder.Target,
    pythonInfo: PythonInfo,
  ): DetectedSelectableInterpreter<PathHolder.Target> {
    return DetectedSelectableInterpreter(
      homePath = pathToPython,
      pythonInfo = pythonInfo,
      true,
    )
  }

  override suspend fun wrapSdk(pythonInterpreter: PythonInterpreter): PythonInterpreterWrapper<PathHolder.Target> {
    return PythonInterpreterWrapper(pythonInterpreter, PathHolder.Target(pythonInterpreter.binaryPathString))
  }

  override fun getBinaryToExec(path: PathHolder.Target, workingDir: Path?): BinaryToExec {
    return BinOnTarget(path.pathString, targetEnvironmentConfiguration, workingDir)
  }

  override suspend fun getSystemPythonFromSelection(
    pathToPython: PathHolder.Target,
    requireSystemPython: Boolean,
  ): PyResult<DetectedSelectableInterpreter<PathHolder.Target>> {
    return when (val cachedPython = getOrValidateSystemPython(pathToPython).getOr { return it }) {
      CachedSystemPython.NotExecutable -> PyResult.localizedError(message("sdk.configuration.path.python.invalid", pathToPython.pathString))
      is CachedSystemPython.Executable -> PyResult.success(cachedPython.interpreter)
    }
  }

  override suspend fun detectSelectableVenv(projectPathPrefix: Path): List<DetectedSelectableInterpreter<PathHolder.Target>> {
    val fullPathOnTarget = pythonLanguageRuntimeConfiguration.pythonInterpreterPath
    val pathHolder = PathHolder.Target(fullPathOnTarget)
    val systemPython = when (val cachedPython = findInitialSystemPython(pathHolder).getOr { return emptyList() }) {
      CachedSystemPython.NotExecutable -> return emptyList()
      is CachedSystemPython.Executable -> cachedPython.interpreter
    }
    return listOf(systemPython)
  }

  override fun resolvePythonBinary(pythonHome: PathHolder.Target): PathHolder.Target {
    val pythonHomeString = pythonHome.pathString
    val platform = targetEnvironmentConfiguration.getPlatformAndRoot().platform
    return PathHolder.Target(VirtualEnvReader().findPythonInPythonRootForTarget(pythonHomeString, platform))
  }

  override fun resolvePythonHome(pythonHomeOrBinary: PathHolder.Target): PathHolder.Target {
    val platform = targetEnvironmentConfiguration.getPlatformAndRoot().platform
    return PathHolder.Target(VirtualEnvReader().resolvePythonHomeFromBinaryOrDir(pythonHomeOrBinary.pathString, platform))
  }

  override fun getVenvName(pythonHome: PathHolder.Target): String? {
    val pythonBinary = resolvePythonBinary(pythonHome)
    val pythonBinaryString = pythonBinary.pathString
    val platform = targetEnvironmentConfiguration.getPlatformAndRoot().platform
    return VirtualEnvReader().getVenvNameForTarget(pythonBinaryString, platform)
  }

  override suspend fun getHomePath(): PathHolder.Target? {
    targetUserInfoLock.withLock { if (this::home.isInitialized) home else null }?.let { return it }

    val homeValue = getEnvVar("HOME").successOrNull ?: return null
    return targetUserInfoLock.withLock {
      if (!this@TargetFileSystem::home.isInitialized) {
        home = PathHolder.Target(homeValue)
      }
      home
    }
  }

  override fun normalizePathToRemote(path: PathHolder.Target): PathHolder.Target {
    val mapper = PythonInterpreterTargetEnvironmentFactory.getTargetWithMappedLocalVfs(targetEnvironmentConfiguration)
    val targetPath = mapper?.getTargetPath(Path.of(path.pathString)) ?: path.pathString
    return PathHolder.Target(targetPath)
  }

  override suspend fun detectEnvironments(
    workingDir: Path,
    uiInfoGetter: (PathHolder.Target) -> PyToolUIInfo?,
  ): List<DetectedSelectableInterpreter<PathHolder.Target>> {
    probeTools(packageManagerToolCommandSpecs).orLogException(LOG) ?: return emptyList()
    val environments = targetUserInfoLock.withLock { detectedEnvironments.orEmpty() }
    return environments.mapNotNull { environment ->
      val pythonInfo = environment.python.toPythonInfo() ?: return@mapNotNull null
      DetectedSelectableInterpreter(
        homePath = environment.path,
        pythonInfo = pythonInfo,
        isBase = false,
        ui = uiInfoGetter(environment.path),
      )
    }
  }

  private suspend fun which(cmd: String): PathHolder.Target? {
    val binaryPathString = executeCommand("which $cmd").getOr { return null }
    val binaryPathOnFS = parsePath(binaryPathString).getOr { return null }
    return binaryPathOnFS
  }

  override suspend fun detectTool(
    toolSpec: ToolCommandSpec,
    filter: (PathHolder.Target) -> Boolean,
  ): PathHolder.Target? = withContext(Dispatchers.IO) {
    val toolName = toolSpec.toolName
    if (toolSpec in packageManagerToolCommandSpecs) {
      val probeResult = probeTools(packageManagerToolCommandSpecs).orLogException(LOG)
      if (probeResult != null) return@withContext probeResult[toolName]?.path
    }
    val fromWhich = which(toolName)?.takeIf(filter)
    if (fromWhich != null) return@withContext fromWhich

    val additionalSearchPaths = resolveToolSearchPaths(toolSpec)
    for (path in additionalSearchPaths) {
      val candidate = parsePath("${path.pathString}/$toolName").successOrNull
        ?.takeIf { filter(it) && fileExists(it) }
      if (candidate != null) return@withContext candidate
    }

    null
  }

  override suspend fun probeTools(
    toolSpecs: List<ToolCommandSpec>,
  ): PyResult<Map<String, ToolProbeResult<PathHolder.Target>>> = withContext(Dispatchers.IO) {
    if (toolSpecs.isEmpty()) return@withContext PyResult.success(emptyMap())

    val probes = toolProbeCache.getOrLoad(toolSpecs) loader@{ missingSpecs ->
      val snapshot = probeTargetTools(missingSpecs, getPythonPathToProbe(), targetProbeWorkingDirectory).getOr { return@loader it }
      updateFromProbe(snapshot)
      PyResult.success(snapshot.tools)
    }.getOr { return@withContext it }

    val result = probes.map { (toolSpec, tool) -> toolSpec.toolName to tool }.toMap()
    PyResult.success(result)
  }

  private suspend fun getPythonPathToProbe(): PathHolder.Target? = targetUserInfoLock.withLock {
    val path = pythonLanguageRuntimeConfiguration.pythonInterpreterPath.takeIf { it.isNotBlank() }?.let { PathHolder.Target(it) }
    path?.takeUnless(systemPythonCache::containsKey)
  }

  private suspend fun findInitialSystemPython(path: PathHolder.Target): PyResult<CachedSystemPython> {
    getCachedSystemPython(path)?.let { return PyResult.success(it) }
    probeTools(packageManagerToolCommandSpecs).getOr { return getOrValidateSystemPython(path) }
    getCachedSystemPython(path)?.let { return PyResult.success(it) }
    return getOrValidateSystemPython(path)
  }

  private suspend fun getCachedSystemPython(path: PathHolder.Target): CachedSystemPython? = targetUserInfoLock.withLock {
    systemPythonCache[path]
  }

  private suspend fun cacheSystemPython(path: PathHolder.Target, python: CachedSystemPython): CachedSystemPython =
    targetUserInfoLock.withLock {
      systemPythonCache.getOrPut(path) { python }
    }

  private suspend fun updateFromProbe(snapshot: TargetProbeSnapshot) {
    val python = snapshot.python
    val cachedPython = python?.let { it.probe.toCachedSystemPython(it.path) }

    targetUserInfoLock.withLock {
      snapshot.home.takeIf { it.isNotBlank() }?.let {
        if (!this@TargetFileSystem::home.isInitialized) home = PathHolder.Target(it)
      }
      snapshot.shell.takeIf { it.isNotBlank() }?.let {
        if (!this@TargetFileSystem::shellImpl.isInitialized) shellImpl = it
      }
      if (python != null && cachedPython != null) {
        systemPythonCache.putIfAbsent(python.path, cachedPython)
      }
      if (detectedEnvironments == null) {
        detectedEnvironments = snapshot.environments
      }
    }
  }

  private fun TargetPythonProbe.toCachedSystemPython(path: PathHolder.Target): CachedSystemPython? {
    return when (this) {
      TargetPythonProbe.NotExecutable -> CachedSystemPython.NotExecutable
      is TargetPythonProbe.Executable -> toPythonInfo()?.let { CachedSystemPython.Executable(createSystemPython(path, it)) }
    }
  }

  private fun TargetPythonProbe.Executable.toPythonInfo(): PythonInfo? {
    val trimmed = versionOutput.trim()
    val languageLevel = getLanguageLevelFromVersionStringSafe(trimmed) ?: return null
    return PythonInfo(languageLevel, freeThreaded, getVersionFromVersionStringSafe(trimmed))
  }

  override suspend fun getFullPath(prefixEnvVar: String, pathComponents: List<String>): PathHolder.Target? {
    val prefix = getEnvVar(prefixEnvVar).successOrNull ?: return null
    return getFullPathWithPrefix(prefix, pathComponents)
  }

  override suspend fun getFullPathFromHome(pathComponents: List<String>): PathHolder.Target? {
    val homePath = getHomePath()?.pathString ?: return null
    return getFullPathWithPrefix(homePath, pathComponents)
  }

  override fun persistCustomToolPath(pathHolder: PathHolder.Target, executable: PyExecutable) = Unit

  override suspend fun flavorAndDataOf(pythonBinary: PathHolder.Target): PyFlavorAndData<*, *> =
    PyFlavorAndData(PyFlavorData.Empty, UnixPythonSdkFlavor.getInstance())

  override suspend fun resolveEnvRef(projectDir: Path, envRef: PyEnvRef): PathHolder.Target? {
    if (!envRef.value.startsWith(USER_HOME_ENV_REF_PREFIX)) return PathHolder.Target(envRef.value)
    return getHomePath()?.let { PathHolder.Target(resolveTargetHomeEnvRef(envRef, it.pathString)) }
  }

  override suspend fun portableEnvRef(projectDir: Path, envRef: PyEnvRef): PyEnvRef {
    if (!envRef.value.startsWith("/")) return envRef
    return getHomePath()?.let { portableTargetEnvRef(envRef.value, it.pathString) } ?: envRef
  }

  override suspend fun sdkHomeAndData(
    pyProject: PyProject,
    ref: PyInterpreterRef,
    knownBinary: PathHolder.Target?,
  ): PyResult<Pair<String, PythonSdkAdditionalData>> {
    val pythonBinary = knownBinary ?: evoProviderOf(ref).getOr { return it }.pythonBinaryOf(pyProject, ref.envRef, this).getOr { return it }
    val data = sdkProviderOf(ref).getOr { return it }.sdkDataOf(pyProject, ref.envRef, pythonBinary, this)
    val targetData = PyTargetAwareAdditionalData(data, targetEnvironmentConfiguration).also { it.interpreterPath = pythonBinary.pathString }
    return PyResult.success(pythonBinary.pathString to targetData)
  }

  override suspend fun resolveInWorkingDir(workingDir: Path, dirName: String): PathHolder.Target? {
    val remoteWorkingDir = executeCommand("pwd", workingDir).successOrNull ?: return null
    return PathHolder.Target("$remoteWorkingDir/$dirName")
  }

  private fun getFullPathWithPrefix(prefix: String, pathComponents: List<String>): PathHolder.Target {
    val resolvedPath = if (pathComponents.isEmpty()) prefix else "$prefix/${pathComponents.joinToString("/")}"
    return PathHolder.Target(resolvedPath)
  }

  private suspend fun executeCommand(cmd: String, workingDir: Path? = null): PyResult<String> {
    val shell = getShell()
    val bin = getBinaryToExec(PathHolder.Target(shell), workingDir)
    // The command reads no local file. The empty upload list maps workingDir to the target and uploads none of its files.
    return ExecService().execGetStdout(bin, Args("-l", "-c", cmd), ExecOptions(uploadBeforeExecution = UploadConfig()))
  }

  private suspend fun getEnvVar(envVarName: String): PyResult<String> = executeCommand("printenv ${envVarName}")

  private suspend fun getShell(): String {
    targetUserInfoLock.withLock { if (this::shellImpl.isInitialized) shellImpl else null }?.let { return it }

    val detectedShell = getShellImpl().orLogException(LOG) ?: "/bin/sh"
    return targetUserInfoLock.withLock {
      if (!this@TargetFileSystem::shellImpl.isInitialized) {
        shellImpl = detectedShell
      }
      shellImpl
    }
  }

  private suspend fun getShellImpl(): PyResult<String> {
    val bin1 = getBinaryToExec(PathHolder.Target("getent"))
    val execService = ExecService()
    val res = execService.execGetStdout(bin1, Args("passwd")).getOr { return it }
    val bin2 = getBinaryToExec(PathHolder.Target("whoami"))
    val user = execService.execGetStdout(bin2).getOr { return it }
    val shell = res.lines().firstOrNull { it.substringBefore(':').contains(user) }?.substringAfterLast(':')
    @Suppress("HardCodedStringLiteral")
    return shell?.let { PyResult.success(it) } ?: PyResult.localizedError("Could not get shell")
  }
}

private sealed interface CachedSystemPython {
  data object NotExecutable : CachedSystemPython

  data class Executable(
    val interpreter: DetectedSelectableInterpreter<PathHolder.Target>,
  ) : CachedSystemPython
}

/**
 * Returns an [EelFileSystem] on the eel of [this] path.
 * If you do not always have a path, use [EelOrJustPath] instead of a `null` path.
 */
internal suspend fun Path.toEelFileSystem(): EelFileSystem = getEelDescriptor().toEelFileSystem()

/**
 * Returns an [EelFileSystem] on [this] eel.
 */
internal suspend fun EelDescriptor.toEelFileSystem(): EelFileSystem = EelFileSystem(toEelApi())

/**
 * The Python versions that the IDE can install on this file system. Only a local file system has them.
 *
 * The first call parses `sdks.json`, so the list is read on [Dispatchers.IO].
 */
internal suspend fun <P : PathHolder> FileSystem<P>.getInstallableInterpreters(): List<InstallableSelectableInterpreter<P>> =
  if (isLocal) {
    withContext(Dispatchers.IO) {
      getSdksToInstall()
        .mapNotNull { sdk ->
          LanguageLevel.fromPythonVersionSafe(sdk.installation.release.version)?.let { it to sdk }
        }
        .sortedByDescending { it.first }
        .map { (languageLevel, sdk) ->
          InstallableSelectableInterpreter(PythonInfo(languageLevel), sdk)
        }
    }
  }
  else emptyList()


private suspend fun <P : PathHolder> FileSystem<P>.resolveToolSearchPaths(toolSpec: ToolCommandSpec): List<P> {
  return toolSpec.searchPathsFor(platformAndRoot.platform).mapNotNull { searchPath ->
    when (searchPath) {
      is ToolSearchPath.AbsolutePath -> parsePath(searchPath.path).successOrNull
      is ToolSearchPath.RelativePath -> getFullPath(searchPath.prefixEnvVar, searchPath.pathComponents)
      is ToolSearchPath.RelativePathFromHome -> getFullPathFromHome(searchPath.pathComponents)
    }
  }
}

// This is a bad design: conda still needs the target configuration.
// TODO: Drop as soon as conda migrates to ExecService
internal val FileSystem<*>.targetEnvironmentConfiguration: TargetEnvironmentConfiguration?
  get() = when (val r = eelOrTarget) {
    is EelOrTarget.IsEel -> null
    is EelOrTarget.IsTarget -> r.target
  }

/** The [PySdkDataProvider] of the manager of [ref], or a failure when no plugin provides that manager. */
private fun sdkProviderOf(ref: PyInterpreterRef): PyResult<PySdkDataProvider> =
  PySdkDataProvider.EP_NAME.findFirstSafe { it.manager == ref.manager }?.let { PyResult.success(it) }
  ?: PyResult.localizedError(PySdkBundle.message("evolution.error.unknown.node", ref.manager.value))

/** The [PyEvoEnvironmentProvider] of the manager of [ref], which finds its environments. */
private fun evoProviderOf(ref: PyInterpreterRef): PyResult<PyEvoEnvironmentProvider> =
  PyEvoEnvironmentProvider.EP_NAME.findFirstSafe { it.tool.fusId == ref.manager }?.let { PyResult.success(it) }
  ?: PyResult.localizedError(PySdkBundle.message("evolution.error.unknown.node", ref.manager.value))
