// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("UnstableApiUsage")

package com.jetbrains.python.sdk.evolution

import com.jetbrains.python.sdk.asModuleOrProject
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Expiry
import com.intellij.icons.AllIcons
import com.intellij.ide.ui.icons.rpcId
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.findProjectOrNull
import com.intellij.platform.util.coroutines.childScope
import com.intellij.psi.PsiManager
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.community.impl.installer.PySdkToInstallManager
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.community.impl.uv.common.UV_UI_INFO
import com.intellij.python.community.services.systemPython.SystemPython
import com.intellij.python.community.services.systemPython.SystemPythonService
import com.intellij.python.hatch.HatchPyTool
import com.intellij.python.processOutput.common.ProcessOutputTopic
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.PyProjectToml
import com.intellij.python.pyproject.model.api.ModuleSdkState
import com.intellij.python.pyproject.model.api.SdkForModuleConfigInstruction
import com.intellij.python.pyproject.model.api.getModuleSdkState
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.pythonProjectBaseDirs
import com.intellij.python.pyproject.model.evolution.readStoredInterpreter
import com.intellij.python.pyproject.model.evolution.setOnWorkspace
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.pytools.backend.PipPyTool
import com.intellij.python.pytools.backend.PyExecutableCache
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.performToolInstallation
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.PyToolProblem
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.PythonInterpreterRoots
import com.intellij.python.sdk.backend.PythonInterpreterUpdater
import com.intellij.python.sdk.backend.asItem
import com.intellij.python.sdk.backend.asUnavailableItem
import com.intellij.python.sdk.backend.detectPythonEnvironment
import com.intellij.python.sdk.backend.detectedEnvironment
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.intellij.python.sdk.backend.evolution.EvoRecreateSpec
import com.intellij.python.sdk.backend.evolution.EvoToolContext
import com.intellij.python.sdk.backend.evolution.EvoWorkspace
import com.intellij.python.sdk.backend.evolution.PyEvoEnvironmentProvider
import com.intellij.python.sdk.backend.evolution.areToolsEnabledFor
import com.intellij.python.sdk.backend.evolution.discoverVenvs
import com.intellij.python.sdk.backend.evolution.evoEnvLeaf
import com.intellij.python.sdk.backend.evolution.nodeId
import com.intellij.python.sdk.backend.evolution.nodeIdFor
import com.intellij.python.sdk.backend.evolution.toDisplayPath
import com.intellij.python.sdk.backend.evolution.toSectionLabel
import com.intellij.python.sdk.backend.evolution.withCreators
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.sdk.backend.toolProblem
import com.intellij.python.sdk.common.EvoRowAction
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.python.sdk.common.evolution.EvoAddNewOptionDto
import com.intellij.python.sdk.common.evolution.EvoBasePythonDto
import com.intellij.python.sdk.common.evolution.EvoCurrentRecreateDto
import com.intellij.python.sdk.common.evolution.EvoLeafDto
import com.intellij.python.sdk.common.evolution.EvoLeafKind
import com.intellij.python.sdk.common.evolution.EvoLoadResultDto
import com.intellij.python.sdk.common.evolution.EvoNodeDto
import com.intellij.python.sdk.common.evolution.EvoNodeIds
import com.intellij.python.sdk.common.evolution.EvoNodeKind
import com.intellij.python.sdk.common.evolution.EvoNodeStats
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.EvoPyStructureDto
import com.intellij.python.sdk.common.evolution.EvoRecreateRequestDto
import com.intellij.python.sdk.common.evolution.EvoSelectResultDto
import com.intellij.python.sdk.common.evolution.PyEvoRegistry
import com.intellij.python.sdk.common.evolution.PyEvoSdkApi
import com.intellij.python.sdk.common.evolution.PyEvoWidgetCollector
import com.intellij.python.sdk.common.evolution.PyInterpreterDto
import com.intellij.python.sdk.common.evolution.evoRefKind
import com.intellij.python.sdk.common.evolution.evoReusesExistingEnv
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.python.uv.backend.UvSystemPythonService
import com.intellij.python.uv.backend.cli.uv.UvPythonEntry
import com.jetbrains.python.Result
import com.jetbrains.python.TraceContext
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.emit
import com.jetbrains.python.getOrNull
import com.jetbrains.python.impl.getToolRootPyProject
import com.jetbrains.python.packaging.PyVersionSpecifiers
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.project.eelDescriptor
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.add.collector.PythonNewInterpreterAddedCollector
import com.jetbrains.python.sdk.add.v2.EelFileSystem
import com.jetbrains.python.sdk.add.v2.FileSystemWithEel
import com.jetbrains.python.sdk.add.v2.PythonAddLocalInterpreterDialog
import com.jetbrains.python.sdk.add.v2.PythonAddLocalInterpreterPresenter
import com.jetbrains.python.sdk.add.v2.PythonSupportedEnvironmentManagers
import com.jetbrains.python.sdk.add.v2.eelDescriptor
import com.jetbrains.python.sdk.add.v2.toEelFileSystem
import com.jetbrains.python.sdk.collectAddInterpreterActions
import com.jetbrains.python.sdk.collectExtraAddInterpreterActions
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.CreateSdkInfoWithTool
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.getInterpreterCreator
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.applySdk
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.dependencyFileContext
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.doSelectInterpreter
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.excludedRoots
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.installBaseIfRequested
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.refreshRebuiltSdk
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.rootScope
import com.jetbrains.python.sdk.evolution.PyEvoSdkApiImpl.slowLoadThreshold
import com.jetbrains.python.sdk.isSdkConfigurationInProgress
import com.jetbrains.python.sdk.updateInterpreterFacts
import com.jetbrains.python.sdk.withSdkConfigurationLock
import com.jetbrains.python.venv.sdk.configuration.PyVenvSdkConfiguration
import com.jetbrains.python.venv.sdk.configuration.requirementsShortcuts
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.pathString
import kotlin.time.Duration as KotlinDuration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val LOG = logger<PyEvoSdkApiService>()

/** The platform group holding every tool's package-manager actions (uv lock/sync, conda export/update, …). */
private const val PACKAGE_MANAGER_ACTIONS_GROUP: String = "PythonPackageManagerActions"

/**
 * How long a rebuild waits for the interpreter's own background refresh before going ahead regardless — see
 * [PyEvoSdkApiImpl.awaitSdkQuiet]. Generous, because the slow part is skeleton generation on a fresh environment; past
 * it the interpreter is most likely held by something that will not let go on its own, and waiting longer only makes
 * the widget look stuck.
 */
private val SDK_QUIESCE_TIMEOUT: KotlinDuration = 20.seconds

/**
 * The statistics identity of [nodeId], taken from the provider that owns it.
 *
 * Asking the provider rather than mapping the id here means a tool never has to be named twice: the node's kind and
 * its `fusId` are declared once, on the provider, and adding a tool changes nothing in the statistics code.
 *
 * An [EvoRowAction.Autoconfigure] row is addressed by the synthetic `shortcuts` node rather than by a provider, so
 * it is reported as [EvoNodeKind.SHORTCUTS]. Its `PyProjectSdkConfigurationExtension` tool id is a different
 * vocabulary from `PyExecutable.fusId` and is deliberately not reported as one.
 */
private fun evoNodeStats(nodeId: String, ref: EvoRowAction? = null): EvoNodeStats {
  if (ref is EvoRowAction.Autoconfigure) return EvoNodeStats(EvoNodeKind.SHORTCUTS)
  if (nodeId == EvoNodeIds.ADVANCED) return EvoNodeStats(EvoNodeKind.ADVANCED)
  val provider =
    PyEvoEnvironmentProvider.EP_NAME.extensionList.firstOrNull { it.nodeId == nodeId } ?: return EvoNodeStats(EvoNodeKind.OTHER)
  return EvoNodeStats(EvoNodeKind.TOOL, provider.tool.fusId.value)
}

/** Descending star ratings for the "Shortcuts" autoconfigure rows: the best (first) option gets a full star, then 4→1. */
private val AUTOCONFIG_RATING_ICONS = listOf(
  AllIcons.Ide.Rating, AllIcons.Ide.Rating4, AllIcons.Ide.Rating3, AllIcons.Ide.Rating2, AllIcons.Ide.Rating1,
)

/**
 * The project's `requires-python` from `pyproject.toml` (or null when absent), so the version pickers offer only
 * versions the project allows (as the v2 dialog does). Shared by the uv/pip and poetry providers.
 */
internal suspend fun requiresPython(baseDir: Path): String? = withContext(Dispatchers.IO) {
  val toml = baseDir.resolve(PY_PROJECT_TOML)
  PyProjectToml.parseOrNull(toml)?.project?.requiresPython
}

/**
 * The system Pythons that can back a new environment under [baseDir], newest first, one entry per minor version — the
 * base-interpreter choice pip, poetry and hatch all offer, since each creates its environment *from* an existing Python
 * rather than providing one (conda does, so it does not use this).
 *
 * Filtered to what can actually work — see [versionFilter], which either keeps the general rules (at least 3.8, the
 * bundled virtualenv's minimum, and within the project's `requires-python`) or obeys [envSpecifiers] instead. Each
 * option's token is the interpreter's own path, which is what the create step consumes.
 *
 * A version the machine has several installs of stays *one* option — the version is what the user picks first — but the
 * installs travel with it in [EvoAddNewOptionDto.bases], so the widget can offer the finer choice. The option's own
 * token is the first of them, keeping the plain "pick a version" click exactly as it was.
 */
internal suspend fun systemPythonOptions(
  baseDir: Path,
  fileSystem: FileSystemWithEel,
  envSpecifiers: String? = null,
): List<EvoAddNewOptionDto> {
  if (useUvPythons(fileSystem)) {
    // A failed uv listing, such as a `required-version` that the installed uv does not meet, leaves the IDE's own scan.
    when (val options = uvPythonOptions(baseDir, fileSystem, envSpecifiers)) {
      is Result.Success -> return options.result
      is Result.Failure -> LOG.info("uv listed no Pythons for $baseDir, the IDE scans instead: ${options.error}")
    }
  }
  val eelApi = fileSystem.eelDescriptor.toEelApi()
  val accepts = versionFilter(baseDir, envSpecifiers)
  val installed = SystemPythonService().findSystemPythons(eelApi).filter { accepts(it.pythonInfo.languageLevel) }
    // groupBy keeps the order within each group, so the option's token names the interpreter the service listed first.
    .groupBy { it.pythonInfo.languageLevel }
  return (installed.keys + installableLevels(fileSystem, accepts, installed.keys)).sortedDescending().map { level ->
    val pythons = installed[level]
                  // Not here, but obtainable: the row offers to install it, and carries the version as its token.
                  ?: return@map EvoAddNewOptionDto(title = level.toPythonVersion(), token = level.toPythonVersion(), installable = true)
    EvoAddNewOptionDto(
      title = level.toPythonVersion(),
      token = pythons.first().pythonBinary.pathString,
      bases = pythons.map { it.toBaseDto() },
    )
  }
}

/**
 * Which Python versions an option list may hold.
 *
 * [envSpecifiers] is a version specifier the *environment* declares, such as `==3.11` or `>=3.8` from the `python`
 * option of a hatch environment. It replaces the two general filters rather than joining them: the environment accepts
 * nothing outside it, so the project's `requires-python` and the 3.8 floor of the bundled virtualenv have nothing left
 * to decide. An environment that asks for 2.7 therefore shows 2.7.
 *
 * Without it the list keeps the general rules: at least 3.8, and within the project's `requires-python`.
 */
private suspend fun versionFilter(baseDir: Path, envSpecifiers: String?): (LanguageLevel) -> Boolean {
  if (envSpecifiers != null) {
    val declared = PyVersionSpecifiers(envSpecifiers)
    return { level -> declared.isValid(level) }
  }
  val spec = PyVersionSpecifiers(requiresPython(baseDir) ?: "")
  return { level -> level.isAtLeast(LanguageLevel.PYTHON38) && spec.isValid(level) }
}

/**
 * Versions the IDE could install and that are not in [installedLevels] — what turns "you do not have 3.12" from a gap
 * in the list into a row offering to get it.
 *
 * Empty when installing is not possible at all: the installer is local-machine only, so a remote interpreter list never
 * offers a download it could not perform.
 */
private suspend fun installableLevels(
  fileSystem: FileSystemWithEel,
  accepts: (LanguageLevel) -> Boolean,
  installedLevels: Set<LanguageLevel>,
): Set<LanguageLevel> {
  val eelApi = fileSystem.eelDescriptor.toEelApi()
  if (SystemPythonService().getInstaller(eelApi) == null) return emptySet()
  val available = withContext(Dispatchers.IO) { PySdkToInstallManager.getAvailableVersionsToInstall().keys }
  return available.filterTo(mutableSetOf()) { it !in installedLevels && accepts(it) }
}

/**
 * Whether uv answers "which Pythons are here" for [fileSystem]'s machine, in place of the IDE's own scan.
 *
 * uv finds the interpreters it manages and the ones other installers left behind, in one process, and it can fetch a
 * version that is missing — so where it is installed it is asked instead of the scan rather than alongside it. What it
 * does *not* see is a version manager's own directory: pyenv reaches uv only through its shims, so a version pyenv
 * holds but does not currently point at is not on this list. The registry key turns the whole thing off.
 */
private suspend fun useUvPythons(fileSystem: FileSystemWithEel): Boolean =
  PyEvoRegistry.useUvSystemPythons && UvSystemPythonService.isAvailable(fileSystem)

/**
 * The same list as [systemPythonOptions] builds, from uv rather than from the IDE's scan.
 *
 * The shape is what the tools consume and cannot change: one option per `major.minor`, newest first, its token the
 * *interpreter path* — pip, poetry and hatch each build an environment from a path — with every install of that version
 * behind it, and a version only uv could fetch offered as one to install first.
 *
 * The project's `requires-python` and an environment's own specifier are applied here rather than handed to uv: uv
 * parses a version request its own way and rejects the poetry-style caret a `pyproject.toml` may hold, while
 * [versionFilter] already answers for every tool.
 */
private suspend fun uvPythonOptions(
  baseDir: Path,
  fileSystem: FileSystemWithEel,
  envSpecifiers: String?,
): PyResult<List<EvoAddNewOptionDto>> {
  val accepts = versionFilter(baseDir, envSpecifiers)
  val entries = UvSystemPythonService.listEntries(fileSystem, baseDir).getOr { return it }
  val uvPythonDir = UvSystemPythonService.uvPythonDir(fileSystem, baseDir)
  return PyResult.success(entries
    // CPython only. uv also offers PyPy and GraalPy, which are a different interpreter rather than another build of
    // this one, and nothing downstream is prepared to have an environment built on one.
    .filter { it.implementation == CPYTHON_IMPLEMENTATION }
    // A version that this IDE has no level for, such as `3.16`, is not offered.
    .mapNotNull { entry -> entry.languageLevelOrNull?.takeIf(accepts)?.let { it to entry } }
    .groupBy({ it.first }, { it.second })
    .entries
    .sortedByDescending { it.key }
    .map { (level, group) -> group.toOption(level.toPythonVersion(), uvPythonDir, fileSystem) })
}

/** uv's name for the interpreter this widget can build environments on. */
private const val CPYTHON_IMPLEMENTATION: String = "cpython"

/**
 * Every build uv named for one `major.minor`, as the one option that version amounts to.
 *
 * The whole list is offered, not only what is installed: uv states which builds it could fetch beside the ones it
 * found, and a build nobody has yet is as choosable as one already here — the row says so, and picking it installs that
 * exact build first.
 *
 * The plain click still lands on an interpreter that exists, so the option's own token is the first installed build.
 * Where the machine has none of this version, the option itself becomes one to install.
 */
private fun List<UvPythonEntry>.toOption(level: @NlsSafe String, uvPythonDir: Path?, fileSystem: FileSystemWithEel): EvoAddNewOptionDto {
  // Newest build first, whether it is here or only offered — the list is read as versions, so an interpreter's patch
  // level is what orders it, not whether it happens to be installed. uv already answers in that order within a version;
  // sorting states it rather than relying on it, and being stable it leaves builds sharing a patch as uv named them.
  val newestFirst = sortedByDescending { it.versionParts.patch }
  // What the row builds on when it is simply clicked: the newest build already on the machine. uv lists a build it
  // would have to fetch beside the ones it found, and the newest of a version is often the former — so taking the
  // newest outright would download an interpreter to stand in for one already here. A version with nothing installed
  // falls back to fetching, and then it is the newest of those.
  val default = newestFirst.firstOrNull { it.path != null } ?: newestFirst.firstOrNull()
  return EvoAddNewOptionDto(
    title = level,
    token = default?.let { it.path ?: it.key } ?: level,
    bases = newestFirst.mapNotNull { it.toBaseDto(uvPythonDir, fileSystem) },
    installable = default?.path == null,
    preRelease = all { it.isPreRelease },
  )
}

/**
 * One build uv named, as an [EvoBasePythonDto] — laid out exactly as [SystemPython.toBaseDto] lays out an install found
 * by the IDE's own scan, so the list reads the same whether uv answered it or not.
 *
 * An installed build is titled by its path, because that is what tells two builds of one version apart: uv's identifier
 * does not — three separate 3.14.5 installs here all report `cpython-3.14.5-macos-aarch64-none`. A build that is not on
 * the machine has no path, so it is titled by that identifier and marked with the download icon.
 *
 * uv gives the path in the form of its own machine, such as `/home/user/...` on WSL, so [fileSystem] parses it on that
 * machine. Do not use [Path.of] here: it reads a Linux path as a path of the Windows IDE. A path that does not parse
 * gives `null`, and the build is not offered.
 */
private fun UvPythonEntry.toBaseDto(uvPythonDir: Path?, fileSystem: FileSystemWithEel): EvoBasePythonDto? {
  val rawPath = path ?: return EvoBasePythonDto(
    title = key,
    version = version,
    icon = AllIcons.Actions.Download.rpcId(),
    token = key,
    installVersion = key,
  )
  val binary = fileSystem.parsePath(rawPath).getOr {
    LOG.warn("uv listed $key at '$rawPath', which is not a path on ${fileSystem.eelDescriptor}: ${it.error}")
    return null
  }.path
  val full = binary.toDisplayPath()
  val elided = binary.toSectionLabel()
  return EvoBasePythonDto(
    title = elided,
    titleTooltip = full.takeIf { it != elided },
    // Straight from uv, which reported it: nothing here ran the interpreter to ask.
    version = version,
    // Only what uv installed carries uv's badge. One uv merely found belongs to whoever put it there, and marking a
    // Homebrew interpreter as uv's would say something untrue about where it came from.
    icon = UV_UI_INFO.icon?.rpcId().takeIf { uvPythonDir != null && binary.normalize().startsWith(uvPythonDir.normalize()) },
    qualifier = PySdkBundle.message("evolution.base.python.free.threaded").takeIf { isFreeThreaded },
    token = binary.pathString,
  )
}

/** One install as an [EvoBasePythonDto]: the path identifies it, its tool's icon and free-threadedness qualify it. */
private fun SystemPython.toBaseDto(): EvoBasePythonDto {
  val full = pythonBinary.toDisplayPath()
  val elided = pythonBinary.toSectionLabel()
  return EvoBasePythonDto(
    title = elided,
    // Only when the elision actually dropped something: a tooltip repeating the visible text is noise.
    titleTooltip = full.takeIf { it != elided },
    // The scan already ran `--version` to build the PythonInfo, so the exact version is free here; the language level
    // is the fallback for a PythonInfo that was derived rather than probed.
    version = pythonInfo.version ?: pythonInfo.languageLevel.toPythonVersion(),
    icon = ui?.icon?.rpcId(),
    qualifier = PySdkBundle.message("evolution.base.python.free.threaded").takeIf { pythonInfo.freeThreaded },
    token = pythonBinary.pathString,
  )
}

/** The local service of [PyEvoSdkApi]. `intellij.python.sdk.rpc.backend` serves it to a remote frontend. */
internal class PyEvoSdkApiService : PyEvoSdkApi by PyEvoSdkApiImpl

private object PyEvoSdkApiImpl : PyEvoSdkApi {
  /**
   * The contributed providers, in the order the widget shows them — which is the order they are registered in, pinned by
   * the `order` attributes on those registrations — minus any whose id cannot address a node.
   *
   * A node id is resolved by lookup ([nodeId]), so two providers sharing one id would make
   * the loser unreachable — every request for that id would land on the winner — and a provider claiming a reserved
   * [EvoNodeIds] id would shadow that node instead. Both are contribution bugs, not user-visible states, so they are
   * logged and dropped here rather than left to surface as a node that silently lists the wrong tool's environments.
   */
  private val providers: List<PyEvoEnvironmentProvider>
    get() {
      val all = PyEvoEnvironmentProvider.EP_NAME.extensionList
      val seen = mutableSetOf<String>()
      return all.filter { provider ->
        val id = provider.nodeId
        when {
          id in EvoNodeIds.RESERVED -> {
            LOG.error("Evo provider ${provider.javaClass.name} claims reserved node id '$id'; dropped")
            false
          }
          !seen.add(id) -> {
            LOG.error("Evo provider ${provider.javaClass.name} duplicates node id '$id'; dropped")
            false
          }
          else -> true
        }
      }
    }

  /**
   * The root "Python Interpreter Widget" coroutine for one built popup tree, keyed by the frontend's per-tree-build
   * `traceId`. Every tool of that tree runs in a child of this scope, so cancelling it (on eviction) cancels all the
   * tree's in-flight commands. A rebuilt tree (new `traceId`) gets a fresh root; a re-open served from the frontend
   * cache makes no calls at all.
   */
  private val rootScopes: Cache<String, CoroutineScope> = Caffeine.newBuilder().maximumSize(50).expireAfterAccess(Duration.ofMinutes(10))
    .removalListener<String, CoroutineScope> { _, scope, _ -> scope?.cancel() }.build()

  private fun rootScope(project: Project, traceId: String): CoroutineScope = rootScopes.get(traceId) { newRootScope(project) }

  /** A fresh "Python Interpreter Widget" root coroutine, parented to the project scope so it is never unparented. */
  private fun newRootScope(project: Project): CoroutineScope = project.service<EvoWidgetTraceScope>().scope.childScope(
    name = "Python Interpreter Widget",
    context = TraceContext(PySdkBundle.message("evolution.trace.widget.root"), null),
  )

  /**
   * Each tool's own coroutine — a child of its tree's [rootScope], wrapped with the tool's [TraceContext] — keyed by
   * `traceId|nodeId`. A tool lists its environments ([loadNode]) and detects their versions ([resolveInterpreterVersion])
   * in this one coroutine, so both share its context and appear together under that tool in the trace view. Recreated
   * when the cached one was already cancelled (e.g. its root expired).
   */
  private val toolScopes: Cache<String, CoroutineScope> = Caffeine.newBuilder().maximumSize(200).expireAfterAccess(Duration.ofMinutes(10))
    .removalListener<String, CoroutineScope> { _, scope, _ -> scope?.cancel() }.build()

  private fun toolScope(project: Project, traceId: String, nodeId: String, label: @Nls String): CoroutineScope {
    toolScopes.getIfPresent("$traceId|$nodeId")?.let { if (it.isActive) return it }
    val root = rootScope(project, traceId)
    return root.childScope(name = label, context = TraceContext(label, root)).also { toolScopes.put("$traceId|$nodeId", it) }
  }

  /**
   * Cached env-list result for tools measured as slow (see [slowLoadThreshold]), keyed by `projectId|pyProjectKey|nodeId`
   * and kept for 10 min. A fast tool is not cached: each open of its submenu scans it again, so a new environment shows
   * at once. A forced reload (the tool's reload icon) refills this entry.
   */
  private val envListCache: Cache<String, EvoLoadResultDto> =
    Caffeine.newBuilder().maximumSize(100).expireAfter(object : Expiry<String, EvoLoadResultDto> {
      // Read the TTL live from the registry on each write, so the flag takes effect without a restart.
      override fun expireAfterCreate(key: String, value: EvoLoadResultDto, currentTime: Long): Long = slowCacheDuration.inWholeNanoseconds
      override fun expireAfterUpdate(key: String, value: EvoLoadResultDto, currentTime: Long, currentDuration: Long): Long =
        slowCacheDuration.inWholeNanoseconds

      override fun expireAfterRead(key: String, value: EvoLoadResultDto, currentTime: Long, currentDuration: Long): Long = currentDuration
    }).build()

  /** Keys (`projectId|pyProjectKey|nodeId`) whose last scan was slow — they use the long-cache + reload-icon strategy. */
  private val slowTools: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** A tool whose env scan takes longer than this is treated as "slow" (long cache + reload icon). Registry-tunable. */
  private val slowLoadThreshold: kotlin.time.Duration
    get() = PyEvoRegistry.slowToolThresholdSeconds.seconds

  /** How long a slow tool's env list stays cached. Registry-tunable. */
  private val slowCacheDuration: kotlin.time.Duration
    get() = PyEvoRegistry.slowToolCacheSeconds.seconds

  /** The number of the last value of [pyProjects], for all projects and subscriptions, see [EvoPyStructureDto.generation]. */
  private val structureGenerations = AtomicLong()

  override suspend fun pyProjects(projectId: ProjectId): Flow<EvoPyStructureDto> {
    val project = projectId.findProjectOrNull() ?: return flowOf(EvoPyStructureDto(emptyList()))
    // A recreated environment on another Python gets new roots, and so a new version, but no new snapshot: the roots of an
    // interpreter are not a part of the structure. So a change of the roots also gives a new number, and the frontend asks
    // the current interpreter again. A change of any interpreter of the project counts, because the reads that follow are
    // cheap. A change of the facts that keeps the roots, such as a new patch version, gives no new number (PY-92971).
    // A changed tool path gives a new number too, so the frontend asks again whether the tool of the interpreter works.
    val snapshots = EvoPyProjectModel.getInstance(project).snapshotFlow()
    val rootsChanges = PythonInterpreterRoots.getInstance(project).changes
    return combine(snapshots, rootsChanges, PyExecutableCache.getInstance().changes) { snapshot, _, _ -> snapshot }.map { snapshot ->
      readAction { EvoPyStructureDto(snapshot.toDtos(), structureGenerations.incrementAndGet()) }
    }
  }

  /**
   * The wire view of one generation, in project-model order.
   *
   * Built here, where it is pushed, and not held on the structure: everything a DTO states lives on the generation
   * already, and only a connected frontend ever asks for one.
   *
   * Under a read action, because the content roots of a module are project-model state.
   */
  private fun EvoPyProjectModel.Snapshot.toDtos(): List<EvoPyProjectDto> = workspaces.flatMap { workspace ->
    workspace.members.map { member ->
      EvoPyProjectDto(
        key = member.key,
        name = member.pyProject.name,
        isMain = member === main,
        // Always the root, a standalone project's own self included: it is its own root, so the key it states is its
        // own, which every reader already treats as "no workspace of its own".
        workspaceRootKey = workspace.rootKey,
        // A ref is computed from the SDK, so building one reads nothing.
        interpreterRef = member.interpreter?.ref,
        // Stated here because only this side knows the project's eel: a client's own machine is the user's laptop
        // even when the project lives on an SSH host (PY-94224).
        toolsEnabled = areToolsEnabledFor(member.pyProject.eelDescriptor),
        // A frontend with no module model of its own matches the open file against these (PY-94235). A generation
        // can outlive a module. A project whose module is gone states no roots and is matched by its key alone — the
        // same rejection `Snapshot.forModule` makes.
        contentRoots = member.pyProject.contentRoots.map { root -> root.path },
      )
    }
  }

  override suspend fun getCurrentInterpreter(projectId: ProjectId, pyProjectKey: String): PyInterpreterDto? {
    val pyProject = resolveTarget(projectId, pyProjectKey)?.pyProject ?: return null
    val project = pyProject.pyProject.project
    // The snapshot waited for the project model, so a widget refresh during startup reads a configured SDK rather than
    // the `null` a half-loaded SDK table answers with — one of the two ways the widget said "No interpreter" for a
    // project that had one (PY-91871).
    // A project whose entry names an interpreter that is gone shows that interpreter as unavailable. A snapshot can come
    // before the registry reads the record of the entry, so the registry answers, and an environment that is there is
    // not shown as gone.
    val entryKey = pyProject.entryKey
    val interpreter = pyProject.interpreter
                      ?: entryKey?.let { PythonInterpreterRegistry.getInstance(project).findEnsuringRecord(it) }
                      ?: return entryKey?.let { unavailableInterpreterDto(project, it) }
    // The other way was here: a remote or target SDK (WSL, SSH, Docker) used to be left out, and is now reported like
    // any other. Nothing below reads the interpreter's machine — the presentation is the label the classic widget
    // shows, and the dependency file is resolved from the module.
    val item = interpreter.asItem()
    val manager = PythonPackageManager.forPythonInterpreter(interpreter)
    return PyInterpreterDto(
      title = item.shortName,
      description = item.description,
      icon = item.icon,
      action = EvoRowAction.Select(item.ref),
      dependencyFileUrl = manager.getRootDependenciesFile()?.virtualFile?.url,
      // Which node's tool made this interpreter, so the popup can promote that one tool and fold the rest away. Null
      // when no node claims its flavor, and the popup then lists them all.
      activeNodeId = providers.nodeIdFor(interpreter),
    )
  }

  override suspend fun getToolWarning(projectId: ProjectId, pyProjectKey: String): EvoLeafDto? {
    val target = resolveTarget(projectId, pyProjectKey) ?: return null
    val problem = target.pyProject.interpreter?.toolProblem() ?: return null
    val name = problem.tool.packageName.name
    // The IDE installs no tool where it offers none (PY-93438). The interpreter still needs its tool there to run.
    val install = problem is PyToolProblem.Missing && problem.canInstall && target.toolsEnabled
    return EvoLeafDto(
      title = PySdkBundle.message(if (install) "python.sdk.install.tool" else "python.sdk.configure.tool", name),
      description = problem.message,
      icon = AllIcons.General.Warning.rpcId(),
      kind = EvoLeafKind.SELECT_ENV,
      action = if (install) EvoRowAction.InstallTool else EvoRowAction.ConfigureTool,
    )
  }

  /** Installs the missing tool of the current interpreter of [target], see [EvoRowAction.InstallTool]. */
  private suspend fun installToolOfInterpreter(target: EvoTarget): EvoSelectResultDto =
    // The end of the lock makes the widget ask everything again, so the warning goes.
    withSdkConfigurationLock(target.workspace.project) {
      when (val problem = target.pyProject.interpreter?.toolProblem()) {
        is PyToolProblem.Missing ->
          problem.tool.performToolInstallation(problem.eelDescriptor.toEelApi())
            .getOr { return@withSdkConfigurationLock it.error.toSelectError(target.workspace.project) }
        // The tool changed after the row was built.
        is PyToolProblem.Broken -> return@withSdkConfigurationLock EvoSelectResultDto.Error(problem.message)
        null -> Unit
      }
      EvoSelectResultDto.Ok
    }

  /**
   * The current interpreter of a project whose interpreter library entry names [key] while the interpreter is
   * unavailable. It carries the problem, so the widget shows it as unavailable and the popup offers what
   * [setupOptionsOf] gives.
   */
  private fun unavailableInterpreterDto(project: Project, key: PythonInterpreterKey): PyInterpreterDto {
    val item = key.asUnavailableItem(project)
    return PyInterpreterDto(
      title = item.shortName,
      description = item.problem?.reason ?: item.description,
      icon = item.icon,
      action = EvoRowAction.Select(item.ref),
      problem = item.problem,
    )
  }

  /**
   * The setup options of [workspace], for its root, which has no interpreter. A root whose interpreter library entry
   * names an unavailable interpreter has one option at most: install the tool of the entry, or make its environment
   * again, see [ModuleSdkState.Unavailable]. No configurator chooses another interpreter for it. Any other root gets the
   * option of each configurator, from the cache unless [fresh].
   */
  private suspend fun setupOptionsOf(workspace: EvoWorkspace, fresh: Boolean): Map<String, CreateSdkInfoWithTool> {
    if (workspace.root.entryKey == null) {
      val options = if (fresh) PyProjectSdkConfigurationExtension.findAllSorted(workspace.pyProject)
                    else PyProjectSdkConfigurationExtension.findAllSortedCached(workspace.pyProject).options
      val byId = options.associateBy { it.configurator.javaClass.name }
      if (options.none { it.configurator is PyVenvSdkConfiguration && it.createSdkInfo is CreateInterpreterInfo.WillCreateEnv }) return byId
      return requirementsShortcuts(workspace.pyProject) + byId
    }
    return when (val state = workspace.pyProject.getModuleSdkState(fresh = fresh)) {
      is ModuleSdkState.Unavailable -> when (val instruction = state.sdkConfigInstruction) {
        is SdkForModuleConfigInstruction.CreateSdkInfoWrapper -> instruction.createSdkInfoWithTool.let { mapOf(it.configurator.javaClass.name to it) }
        is SdkForModuleConfigInstruction.SameAs, null -> emptyMap()
      }
      is ModuleSdkState.HasSdk, is ModuleSdkState.NoSdk -> emptyMap()
    }
  }

  override suspend fun listNodes(projectId: ProjectId, pyProjectKey: String): List<EvoNodeDto> {
    val target = resolveTarget(projectId, pyProjectKey) ?: return emptyList()
    // The tools do not work on a non-local eel yet, so only "Custom" stays (PY-93438).
    if (!target.toolsEnabled) return listOf(AdvancedEvoNode.node)
    val fileSystem = eelFileSystem(target.workspace)
    // One context for the whole probe, so the tools share what it memoizes and the system Pythons are enumerated once
    // rather than once per tool.
    val context = target.toolContext(fileSystem)
    // Availability is probed before any popup tree exists, so use a transient root with one child coroutine per tool.
    val root = newRootScope(target.workspace.project)
    return try {
      // Probe every tool in PARALLEL (each on IO): first-time detection may spawn a process per tool, so launch all
      // probes first and only then await, making the total wait the slowest tool rather than the sum. (The detection
      // itself is off-EDT and cached inside PyExecutableCache; this only stops us from serializing the tools.)
      val available = providers.map { provider ->
          root.childScope(name = provider.label, context = TraceContext(provider.label, root))
            .async(Dispatchers.IO) { provider.isAvailable(context) }
        }.awaitAll()
      // The "Custom" node comes last. It has no tool, so it is always there.
      providers.filterIndexed { i, _ -> available[i] }.map { it.getNode() } + AdvancedEvoNode.node
    }
    finally {
      root.cancel()
    }
  }

  override suspend fun listShortcuts(projectId: ProjectId, pyProjectKey: String): List<EvoLeafDto> {
    val target = resolveTarget(projectId, pyProjectKey) ?: return emptyList()
    // Each row runs a tool, and the tools do not work on a non-local eel yet (PY-93438).
    if (!target.toolsEnabled) return emptyList()
    val workspace = target.workspace
    // The whole section is about the workspace root, never about the member the user is looking at: a tool workspace
    // holds one environment and the tools are driven from its root. Listing and running a row therefore ask one
    // Python project, so a row can no longer be offered for one project and then act on another (PY-92193).
    // Only at setup time (no interpreter yet): listing evaluates every configurator, so we never do it once an SDK is
    // set. The snapshot waited for the project model, and that matters here too: a `null` read during startup offered
    // a project that already had an interpreter the whole "Shortcuts" section (PY-91871).
    if (workspace.root.interpreter != null) return emptyList()
    // Every setup option the IDE can offer for this module (the same set the "no interpreter configured" inspection
    // ranks), sorted best-first. A single tool can have several configurators with the same suggestion (e.g. uv's "uv"
    // and "uvBase" both offer "Set up uv environment"), so collapse by the visible label and keep the first
    // (best-sorted) — its configurator drives selection. Each row runs that option
    // (EvoRowAction.Autoconfigure(configurator) → autoconfigureInterpreter).
    // The cached probe: the widget re-reads this whenever the project model ticks, and each configurator answers by
    // running its tool — one project open used to mean several `poetry check --lock` runs.
    return setupOptionsOf(workspace, fresh = false).entries.distinctBy { it.value.createSdkInfo.intentionName }
      .mapIndexed { index, (id, option) ->
        val info = option.createSdkInfo
        if (info is CreateInterpreterInfo.BrokenTool) EvoLeafDto(
          title = info.intentionName,
          description = info.reason,
          icon = AllIcons.General.Warning.rpcId(),
          kind = EvoLeafKind.SELECT_ENV,
          action = EvoRowAction.ConfigureTool,
        )
        else EvoLeafDto(
          title = option.createSdkInfo.intentionName,
          // Rank by position, best-first (as the old Autoconfigure node did): only the top option gets a full star.
          icon = AUTOCONFIG_RATING_ICONS.getOrElse(index) { AllIcons.Ide.Rating1 }.rpcId(),
          kind = EvoLeafKind.SELECT_ENV,
          action = EvoRowAction.Autoconfigure(id),
        )
      }
  }

  override suspend fun loadNode(
    projectId: ProjectId,
    pyProjectKey: String,
    nodeId: String,
    traceId: String,
    forceRefresh: Boolean,
  ): EvoLoadResultDto {
    val target =
      resolveTarget(projectId, pyProjectKey) ?: return EvoLoadResultDto.Error(PySdkBundle.message("evolution.error.pyproject.not.found",
                                                                                                  pyProjectKey))
    if (nodeId == EvoNodeIds.ADVANCED) return AdvancedEvoNode.loadSections(target.toolContext(eelFileSystem(target.workspace)))
    val provider =
      providers.firstOrNull { it.nodeId == nodeId } ?: return EvoLoadResultDto.Error(PySdkBundle.message("evolution.error.unknown.node",
                                                                                                            nodeId))
    val cacheKey = "$projectId|$pyProjectKey|$nodeId"
    if (cacheKey in slowTools && !forceRefresh) {
      envListCache.getIfPresent(cacheKey)?.let { return it }
    }
    // Named here, from every provider at once, so each node reads one environment's maker the same way.
    val discovered = discoverVenvs(baseDirs(target.workspace), excludedRoots(target)).withCreators(providers)
    // Run (and time) the tool's env listing in the tool's own coroutine.
    val timed = measureTimedValue {
      toolScope(target.workspace.project, traceId, provider.nodeId, provider.label).async {
        val context = target.toolContext(eelFileSystem(target.workspace))
        val loaded = provider.loadSections(context, discovered)
        // The node's own decorations: its add-new flow, then whatever else the tool adds (hatch's version pickers),
        // and last the rows it offers to rebuild — last because a decoration can still mark a row unavailable, and an
        // unavailable row is not one to destroy.
        withRecreate(provider.decorate(context, withProviderAddNewEnv(loaded, provider, context)), provider, context)
      }.await()
    }
    // Slow tools get the long cache + reload icon. A fast tool is not cached, so each load scans it again.
    val slow = timed.duration > slowLoadThreshold
    if (slow) slowTools.add(cacheKey) else slowTools.remove(cacheKey)
    val result = (timed.value as? EvoLoadResultDto.Ok)?.copy(refreshable = slow) ?: timed.value
    if (slow && result is EvoLoadResultDto.Ok) envListCache.put(cacheKey, result)
    return result
  }

  override suspend fun listAssociatedInterpreters(projectId: ProjectId, pyProjectKey: String): List<PyInterpreterDto> {
    val pyProject = resolveTarget(projectId, pyProjectKey)?.pyProject?.pyProject ?: return emptyList()
    // Only the interpreters that this Python project owns, see PythonInterpreterRegistry.interpreters.
    return PythonInterpreterRegistry.getInstance(pyProject.project).interpreters(pyProject).distinct().map { interpreter ->
        val item = interpreter.asItem()
        PyInterpreterDto(
          title = item.shortName,
          description = item.problem?.reason ?: item.description,
          icon = item.icon,
          action = EvoRowAction.Select(item.ref),
          // The popup marks and disables the row of an interpreter that cannot run, as All Interpreters does.
          problem = item.problem,
        )
      }
  }

  /**
   * Times [doSelectInterpreter] and reports its outcome.
   *
   * A wrapper rather than log calls inside, because that function returns from a dozen places (every provider failure
   * is its own early return) and an `interpreter.applied` that only fired on some of them would silently under-report
   * exactly the failures we want to see. Whether a base Python had to be downloaded is read off the incoming ref
   * rather than plumbed out of the install step: [installBaseIfRequested] installs precisely when
   * `CreateEnv.installPythonVersion` is set.
   */
  override suspend fun selectInterpreter(
    projectId: ProjectId,
    pyProjectKey: String,
    ref: EvoRowAction,
    nodeId: String,
    traceId: String,
  ): EvoSelectResultDto {
    if (ref == EvoRowAction.InstallTool) {
      val target = resolveTarget(projectId, pyProjectKey)
                   ?: return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.pyproject.not.found", pyProjectKey))
      return installToolOfInterpreter(target)
    }
    val startedAt = System.nanoTime()
    val result = doSelectInterpreter(projectId, pyProjectKey, ref, nodeId, traceId)
    // No project means resolvePyProject already failed; there is nothing to attribute the event to.
    projectId.findProjectOrNull()?.let { project ->
      PyEvoWidgetCollector.interpreterApplied(
        project = project,
        node = evoNodeStats(nodeId, ref),
        refKind = ref.evoRefKind(),
        outcome = when (result) {
          is EvoSelectResultDto.Ok -> PyEvoWidgetCollector.Outcome.OK
          is EvoSelectResultDto.Error -> PyEvoWidgetCollector.Outcome.ERROR
        },
        downloadedBase = (ref as? EvoRowAction.CreateEnv)?.installPythonVersion != null,
        durationMs = (System.nanoTime() - startedAt) / 1_000_000,
      )
    }
    return result
  }

  private suspend fun doSelectInterpreter(
    projectId: ProjectId,
    pyProjectKey: String,
    ref: EvoRowAction,
    nodeId: String,
    traceId: String,
  ): EvoSelectResultDto {
    val target =
      resolveTarget(projectId, pyProjectKey) ?: return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.pyproject.not.found",
                                                                                                    pyProjectKey))
    val workspace = target.workspace
    val fileSystem = eelFileSystem(workspace)
    if (ref is EvoRowAction.Autoconfigure) return autoconfigureInterpreter(workspace, fileSystem, ref.configurator)
    // The whole create-or-select + apply runs under the SDK-configuration lock, which serializes concurrent
    // configuration and (via withBackgroundProgress) shows a visible task; the widget spinners on the same lock
    // (see isSdkConfigurationInProgress). The tool creators' own withProgressText steps attach to that progress.
    return withSdkConfigurationLock(workspace.project) {
      // A row that offered an interpreter the machine does not have: install it first, then carry on with the ref
      // pointing at what landed. Done here rather than in a provider — which interpreter backs a new environment is the
      // core's business, so every tool gets "install it if it is missing" without knowing installation exists.
      val ref = inToolTrace(workspace.project, traceId, nodeId) {
        installBaseIfRequested(ref, fileSystem, workspace.baseDir)
      }.getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
      val pythonInterpreter = when (ref) {
        // The manager of the ref builds the interpreter, whichever node the row was shown on. The registry returns
        // the interpreter the project already has, so selecting one of the project's own interpreters adds nothing. A
        // failure carries its own message (an ExecError keeps the command and its output), so it is reported once here
        // rather than by each provider.
        is EvoRowAction.Select -> managedSdk(ref.ref, target, fileSystem, traceId) { provider, context, ref ->
          provider.createInterpreter(context, ref)
        }.getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
        is EvoRowAction.CreateEnv -> selectedSdk(nodeId, target, fileSystem, traceId) { provider, context ->
          provider.createSdkForNewEnv(context, ref)
        }.getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
        is EvoRowAction.Autoconfigure -> error("handled above")
        EvoRowAction.InstallTool -> error("handled in selectInterpreter")
        EvoRowAction.ConfigureTool -> error("the frontend opens the settings")
      }
      val applied =
        workspace.applySdk(pythonInterpreter).getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
      // Keeps `python.new.interpreter.added` continuous across the classic→evo widget migration: without this, every
      // interpreter configured through the widget — now the default in both PyCharm and IDEA — is missing from that
      // group, and the series reads as a decline in interpreter creation rather than a change of entry point.
      PythonNewInterpreterAddedCollector.logPythonNewInterpreterAdded(applied, ref.evoReusesExistingEnv())
      EvoSelectResultDto.Ok
    }
  }

  override suspend fun recreateEnvironment(
    projectId: ProjectId,
    pyProjectKey: String,
    nodeId: String,
    request: EvoRecreateRequestDto,
    traceId: String,
  ): EvoSelectResultDto {
    val startedAt = System.nanoTime()
    val result = doRecreateEnvironment(projectId, pyProjectKey, nodeId, request, traceId)
    projectId.findProjectOrNull()?.let { project ->
      PyEvoWidgetCollector.interpreterApplied(
        project = project,
        node = evoNodeStats(nodeId),
        // A rebuild always ends in an environment this tool made, whatever stood there before.
        refKind = PyEvoWidgetCollector.RefKind.CREATE_ENV,
        outcome = when (result) {
          is EvoSelectResultDto.Ok -> PyEvoWidgetCollector.Outcome.OK
          is EvoSelectResultDto.Error -> PyEvoWidgetCollector.Outcome.ERROR
        },
        downloadedBase = request.installPythonVersion != null,
        durationMs = (System.nanoTime() - startedAt) / 1_000_000,
      )
    }
    return result
  }

  /**
   * Destroys one environment and builds it again on another base Python.
   *
   * Takes the same SDK-configuration lock the select path takes, for the same two reasons: it serializes concurrent
   * configuration, and the widget's spinner reads that lock. The install-if-missing step is the select path's as well,
   * so a rebuild onto a version this machine lacks behaves the way a create onto one does.
   *
   * The ownership gate is checked again here, under the lock. The path came back off the wire, and this is the one call
   * that deletes something: a broken round trip must not be able to name a directory outside the project.
   */
  private suspend fun doRecreateEnvironment(
    projectId: ProjectId,
    pyProjectKey: String,
    nodeId: String,
    request: EvoRecreateRequestDto,
    traceId: String,
  ): EvoSelectResultDto {
    val target =
      resolveTarget(projectId, pyProjectKey) ?: return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.pyproject.not.found",
                                                                                                    pyProjectKey))
    val workspace = target.workspace
    val fileSystem = eelFileSystem(workspace)
    return withSdkConfigurationLock(workspace.project) {
      awaitSdkQuiet(workspace.pyProject, request.interpreterRef)
      val baseToken = inToolTrace(workspace.project, traceId, nodeId) {
        installedBaseToken(request.baseToken, request.installPythonVersion, fileSystem, workspace.baseDir)
      }.getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
      val spec = EvoRecreateSpec(baseToken, request.syncPackages)
      val pythonInterpreter = managedSdk(request.interpreterRef, target, fileSystem, traceId) { provider, context, ref ->
        provider.recreateEnv(context, ref, spec)
      }.getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
      refreshRebuiltSdk(pythonInterpreter, workspace.project)
      val applied =
        workspace.applySdk(pythonInterpreter).getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
      PythonNewInterpreterAddedCollector.logPythonNewInterpreterAdded(applied, false)
      EvoSelectResultDto.Ok
    }
  }

  /**
   * Waits, briefly, for the background refresh of the interpreter that [ref] names to finish before its environment is
   * destroyed.
   *
   * A refresh runs that interpreter — it reads its version, its paths, its packages, and generates its skeletons — and
   * on Windows a running executable cannot be deleted at all. So a rebuild started while one is in flight deletes
   * everything around `python.exe` and then fails on the binary itself, leaving a half-emptied environment that the
   * create step cannot use either (PY-92488).
   *
   * A rebuild is what makes this likely rather than rare: it ends by refreshing the SDK it rebuilt
   * ([refreshRebuiltSdk]), so a second rebuild of the same environment races the first one's refresh. Deleting also
   * fires VFS events under the interpreter's own roots, and those schedule a refresh of their own
   * (`PythonPackageManagerServiceImpl` watches them).
   *
   * Waiting rather than refusing, because the refresh ends on its own and the user asked for a rebuild. The wait is
   * bounded because nothing here can make it end: skeleton generation on a fresh environment runs for a while, and a
   * console or a debug session holding the interpreter never ends by itself. Past the bound the rebuild goes ahead and
   * reports what it finds — which, where the interpreter is genuinely held, is the message [deleteEnvDir] gives an
   * `AccessDeniedException`, naming the environment as in use rather than saying only that a delete failed.
   */
  private suspend fun awaitSdkQuiet(pyProject: PyProject, ref: PyInterpreterRef) {
    val interpreter = PythonInterpreterRegistry.getInstance(pyProject.project).interpreters(pyProject)
                        .firstOrNull { it.ref == ref } ?: return
    withTimeoutOrNull(SDK_QUIESCE_TIMEOUT) {
      PythonInterpreterUpdater.getInstance(pyProject.project).awaitUpdate(interpreter)
    } ?: LOG.info("Evo: '${interpreter.ref}' is still refreshing after ${SDK_QUIESCE_TIMEOUT}; rebuilding anyway")
  }

  /**
   * Installs the base interpreter a [EvoRowAction.CreateEnv] asks for, and returns the ref pointing at what landed.
   * Any other ref, and any `CreateEnv` that already names an interpreter, is returned untouched.
   *
   * The install only reports success, so the interpreter has to be found by re-scanning afterwards — and the scan must
   * be forced, since the cached list is the one the options were built from and predates the install.
   */
  private suspend fun installBaseIfRequested(ref: EvoRowAction, fileSystem: EelFileSystem, baseDir: Path): PyResult<EvoRowAction> {
    val create = ref as? EvoRowAction.CreateEnv ?: return PyResult.success(ref)
    if (create.installPythonVersion == null) return PyResult.success(ref)
    val token = installedBaseToken(create.token, create.installPythonVersion, fileSystem, baseDir).getOr { return it }
    return PyResult.success(create.copy(token = token, installPythonVersion = null))
  }

  /**
   * Re-reads the version and the paths of an SDK whose environment was just rebuilt.
   *
   * The IDE keeps one SDK per interpreter path, and a rebuild keeps the path — so `createSdk` finds that SDK and adopts
   * it rather than making another, which also means it never sets its paths up again. Everything the SDK cached still
   * describes the environment that was destroyed: the old version string, the old standard library, the old packages.
   * Without this the widget goes on showing the Python that is no longer there.
   *
   * Done here, once, rather than in each provider: whichever tool rebuilt it, the interpreter behind that path is a
   * different one now. A refresh that fails is logged and nothing more — the environment is already rebuilt, and there
   * is nothing to undo.
   */
  private suspend fun refreshRebuiltSdk(pythonInterpreter: PythonInterpreter, project: Project) {
    val updated = updateInterpreterFacts(pythonInterpreter, project) is com.jetbrains.python.Result.Success
    if (!updated) LOG.warn("Evo: rebuilt ${pythonInterpreter.detectedEnvironment?.pythonBinaryPath ?: pythonInterpreter}, but could not re-read its version and paths")
  }

  /**
   * The base interpreter to build on: [token] as it stands, or the interpreter that lands after [installPythonVersion]
   * is installed.
   *
   * Written against a bare token rather than a ref, because a rebuild asks the same question a create does and carries
   * no ref to ask it with.
   */
  private suspend fun installedBaseToken(
    token: String,
    installPythonVersion: String?,
    fileSystem: EelFileSystem,
    baseDir: Path,
  ): PyResult<String> {
    val version = installPythonVersion ?: return PyResult.success(token)
    // Installed by whoever listed it. uv offered this version, so uv is what has it — and it fetches into its own
    // directory without asking for administrator rights, which the IDE's installer cannot always avoid.
    if (useUvPythons(fileSystem)) {
      val installed = UvSystemPythonService.installPython(fileSystem, baseDir, version).getOr { return it }
      return PyResult.success(installed.pathString)
    }
    // An EelFileSystem always has a descriptor, unlike the generic FileSystem the option listing works with.
    val eelApi = fileSystem.eelDescriptor.toEelApi()
    val installer = SystemPythonService().getInstaller(eelApi)
                    ?: return PyResult.localizedError(PySdkBundle.message("evolution.error.install.unavailable", version))
    installer.installLatestPython(PyVersionSpecifiers("==$version.*"))
      .getOr { return PyResult.localizedError(PySdkBundle.message("evolution.error.install.failed", version, it.error)) }
    val installed = SystemPythonService().findSystemPythons(eelApi, forceRefresh = true)
                      .firstOrNull { it.pythonInfo.languageLevel.toPythonVersion() == version } ?: return PyResult.localizedError(
      PySdkBundle.message("evolution.error.install.not.found", version))
    return PyResult.success(installed.pythonBinary.pathString)
  }

  /** Runs [build] on the provider owning [nodeId], or fails when no provider claims it (an unknown or removed tool). */
  private suspend fun selectedSdk(
    nodeId: String,
    target: EvoTarget,
    fileSystem: EelFileSystem,
    traceId: String,
    build: suspend (PyEvoEnvironmentProvider, EvoToolContext) -> PyResult<PythonInterpreter>,
  ): PyResult<PythonInterpreter> {
    val (provider, context) = toolContextFor(nodeId, target, fileSystem)
                              ?: return PyResult.localizedError(PySdkBundle.message("evolution.error.unknown.node", nodeId))
    return inToolTrace(target.workspace.project, traceId, nodeId) { build(provider, context) }
  }

  /**
   * Runs [build] on the provider whose tool is the manager of [ref]. Fails when no provider manages it: an unknown
   * or removed tool.
   */
  private suspend fun managedSdk(
    ref: PyInterpreterRef,
    target: EvoTarget,
    fileSystem: EelFileSystem,
    traceId: String,
    build: suspend (PyEvoEnvironmentProvider, EvoToolContext, PyInterpreterRef) -> PyResult<PythonInterpreter>,
  ): PyResult<PythonInterpreter> {
    val provider = providers.firstOrNull { it.tool.fusId == ref.manager }
                   ?: return PyResult.localizedError(PySdkBundle.message("evolution.error.unknown.node", ref.manager.value))
    val context = target.toolContext(fileSystem)
    return inToolTrace(target.workspace.project, traceId, provider.nodeId) { build(provider, context, ref) }
  }

  /**
   * Runs [block] in [nodeId]'s own coroutine under the widget root for [traceId].
   *
   * Everything a tool runs belongs under that tool in the process list, whether it is listing environments or building
   * one. Creating and rebuilding used to fall outside it — the commands appeared beside the widget's tree rather than
   * within it — because only the read paths were scoped.
   */
  private suspend fun <T> inToolTrace(project: Project, traceId: String, nodeId: String, block: suspend () -> T): T =
    toolScope(project, traceId, nodeId, providerLabel(nodeId)).async { block() }.await()

  /** The display name of the tool behind [nodeId], or the id itself when no provider claims it. */
  private fun providerLabel(nodeId: String): @Nls String = providers.firstOrNull { it.nodeId == nodeId }?.label ?: nodeId

  /**
   * Turns a failed selection into the widget's error result, and reports it to the [ErrorSink] on the way out.
   *
   * The sink is what renders an [com.jetbrains.python.errorProcessing.ExecError] as the process-execution-error dialog,
   * with the command, its exit code and its output — the only place the user can see why a tool refused. Doing it here
   * means every provider reports the same way, once.
   */
  private suspend fun PyError.toSelectError(project: Project): EvoSelectResultDto.Error {
    ErrorSink().emit(this, project)
    return EvoSelectResultDto.Error(message)
  }

  /**
   * Assigns [sdk] to every module the interpreter belongs to — the whole workspace when the module takes part in one
   * ([EvoWorkspace.members]), since a uv/poetry workspace has a single shared environment and leaving the siblings
   * on their previous interpreter would make the same environment disagree with itself across the project.
   *
   * Uses [setPythonInterpreter] (the setter the inspection's fix and the add-interpreter dialog use): it does the EDT
   * write, promotes the SDK to the project level when the module is the project root, and excludes the inner venv.
   * The widget does not read the snapshot back, so it does not wait for it. Must be called under the SDK-configuration
   * lock.
   */
  private suspend fun EvoWorkspace.applySdk(pythonInterpreter: PythonInterpreter): PyResult<PythonInterpreter> =
    setOnWorkspace(pythonInterpreter)

  /**
   * Runs the setup option of the configurator [configuratorId] (a "Shortcuts" row) for the module — the same work the "no interpreter configured"
   * inspection's fix does. The option is re-resolved (its `sdkCreator` can't cross RPC): an existing/creatable env is
   * created and applied; a not-yet-installed tool is installed first (then the env is created in the same click if it
   * became available). Runs under the SDK-configuration lock (so the widget spinner shows and the resulting
   * `rootsChanged` refreshes it); the lock is held once here, so the tool creators must not take it themselves.
   */
  private suspend fun autoconfigureInterpreter(workspace: EvoWorkspace, fileSystem: EelFileSystem, configuratorId: String): EvoSelectResultDto {
    // The Python project [listShortcuts] built the row from, so the row runs where it was offered.
    val pyProject = workspace.pyProject
    return withSdkConfigurationLock(workspace.project) {
      // TOCTOU: an SDK may have appeared since the row was listed. Logged, because from the outside this reads exactly
      // like a click that failed — the row is gone and no environment was made for it.
      // The stored entry, because the snapshot may not hold one that another writer set under this lock a moment ago.
      pyProject.readStoredInterpreter()?.let {
        LOG.info("Evo: '$configuratorId' for '${pyProject.name}' did nothing, because '${it.ref}' was configured meanwhile")
        return@withSdkConfigurationLock EvoSelectResultDto.Ok
      }
      val option = setupOptionsOf(workspace, fresh = true)[configuratorId]
                   ?: return@withSdkConfigurationLock optionGoneError(configuratorId, pyProject)
      when (val info = option.createSdkInfo) {
        is CreateInterpreterInfo.ExistingEnv, is CreateInterpreterInfo.WillCreateEnv -> {
          workspace.applyAutoconfigOption(option).getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
          EvoSelectResultDto.Ok
        }
        // The tool broke after the row was built.
        is CreateInterpreterInfo.BrokenTool -> EvoSelectResultDto.Error(info.reason)
        is CreateInterpreterInfo.WillInstallTool -> {
          // The option's tool isn't installed: install it (like the inspection's install fix), then re-resolve and,
          // if the option became creatable, create & apply the env in the same click.
          val tool = PyTool.findByPackageName(info.toolToInstall) ?: return@withSdkConfigurationLock optionGoneError(configuratorId, pyProject)
          val installed = tool.performToolInstallation(fileSystem.eelDescriptor.toEelApi())
            .getOr { return@withSdkConfigurationLock it.error.toSelectError(workspace.project) }
          info.pathPersister(installed)
          // The tool exists now, so every cached answer that was computed without it is wrong — drop this project's,
          // the way `pathPersister` just dropped the executable-detection one.
          PyProjectSdkConfigurationExtension.invalidateCached(workspace.pyProject)
          // An unavailable entry has one option, whose configurator can differ from the one of the installation row.
          val options = setupOptionsOf(workspace, fresh = true)
          (options[configuratorId] ?: options.values.singleOrNull()?.takeIf { workspace.root.entryKey != null })?.let {
            workspace.applyAutoconfigOption(it)
              .getOr { failure -> return@withSdkConfigurationLock failure.error.toSelectError(workspace.project) }
          }
          EvoSelectResultDto.Ok
        }
      }
    }
  }

  /**
   * The failure for a "Shortcuts" row whose option the re-resolve no longer finds.
   *
   * The row was built from a cached probe, so the project can have changed under it. Nothing ran, so there is no tool
   * output to show and no [ErrorSink] to report to. The log line names the configurator, which the one-line widget
   * error cannot.
   */
  private fun optionGoneError(configuratorId: String, pyProject: PyProject): EvoSelectResultDto.Error {
    LOG.warn("Evo: '$configuratorId' no longer offers to set up '${pyProject.name}'")
    return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.select.failed"))
  }

  /**
   * Creates the env for a resolved setup [option] and assigns it across the workspace ([applySdk]), mirroring the
   * inspection's `setSdkUsingCreateSdkInfo`. Must be called under the SDK-configuration lock.
   *
   * The tool's own failure is carried out rather than dropped. It holds the command, its exit code and its output, and
   * the caller reports it the way the tool nodes report theirs. A dropped failure left the click with no visible
   * result at all (PY-92192).
   */
  private suspend fun EvoWorkspace.applyAutoconfigOption(option: CreateSdkInfoWithTool): PyResult<Unit> {
    // [EvoWorkspace.pyProject] is the root's, as everything on this path uses. The creator resolves its own working
    // directory from the project it is handed, so handing it a member built the environment in the member's directory.
    val sdk = when (val info = option.createSdkInfo) {
      // Both carry a creator (smart-cast to CreateSdkInfoWithSdkCreator in this branch); a not-yet-installed tool has none.
      is CreateInterpreterInfo.ExistingEnv, is CreateInterpreterInfo.WillCreateEnv -> info.getInterpreterCreator(pyProject).createInterpreter()
        .getOr { return it }
      // Never taken: every caller checks the option kind first. Stated as an error rather than a silent `false`.
      is CreateInterpreterInfo.WillInstallTool -> return PyResult.localizedError(PySdkBundle.message("evolution.error.select.failed"))
      is CreateInterpreterInfo.BrokenTool -> return PyResult.localizedError(info.reason)
    }
    // A tool root outside the widget's own workspace (a differently-scoped tool) still gets the SDK, as before. The
    // widget's workspace is tool-agnostic, so a tool that declares another root is not covered by [EvoWorkspace].
    val applied = applySdk(sdk).getOr { return it }
    pyProject.getToolRootPyProject(option.configurator.tool)?.setPythonInterpreter(applied, waitForSnapshot = false)?.getOr { return it }
    // Same continuity argument as in doSelectInterpreter: a "Shortcuts" row configures an interpreter too, and the
    // `python.sdk.configuration` events these options already emit describe the env creation, not the SDK that landed.
    PythonNewInterpreterAddedCollector.logPythonNewInterpreterAdded(applied, isPreviouslyConfigured = false)
    return PyResult.success(Unit)
  }

  override suspend fun showToolProcessOutput(projectId: ProjectId, nodeId: String, traceId: String) {
    // Only a scope that already exists: toolScope would mint a fresh trace, which no process was ever run under.
    val trace = toolScopes.getIfPresent("$traceId|$nodeId")?.coroutineContext?.get(TraceContext) ?: return
    ProcessOutputTopic.sendOpenToolWindowByTraceUuidEvent(trace.uuid, projectId, openIfNotFound = true)
  }

  override suspend fun sdkConfigurationInProgress(projectId: ProjectId): Flow<Boolean> =
    projectId.findProjectOrNull()?.isSdkConfigurationInProgress ?: flowOf(false)

  override suspend fun listPackageManagerActions(projectId: ProjectId, pyProjectKey: String): List<EvoLeafDto> {
    val target = resolveTarget(projectId, pyProjectKey) ?: return emptyList()
    // These are tool actions, and the tools do not work on a non-local eel yet (PY-93438).
    if (!target.toolsEnabled) return emptyList()
    val group = ActionUtil.getAction(PACKAGE_MANAGER_ACTIONS_GROUP) as? DefaultActionGroup ?: return emptyList()
    val actionManager = ActionManager.getInstance()
    val context = target.dependencyFileContext() ?: return emptyList()

    // Each action gates itself in `update()`, by resolving its package manager from the dependency file in the context
    // it is given. Run that here rather than let the frontend do it: these are backend classes, so a frontend
    // ActionManager answers with the delegating wrapper registered for the id, whose update() decides nothing and
    // leaves every row visible (PY-92487).
    return group.getChildren(actionManager).filterNot { it is Separator }.mapNotNull { action ->
      val actionId = actionManager.getId(action) ?: return@mapNotNull null
      val presentation = action.templatePresentation.clone()
      val event = AnActionEvent.createEvent(context, presentation, ActionPlaces.POPUP, ActionUiKind.POPUP, null)
      // A BGT update runs in a read action, and `update()` relies on it.
      readAction { ActionUtil.updateAction(action, event) }
      if (!presentation.isVisible) return@mapNotNull null
      EvoLeafDto(
        title = presentation.text ?: actionId,
        description = presentation.description,
        icon = (presentation.icon ?: AllIcons.Actions.Install).rpcId(),
        kind = EvoLeafKind.ACTION,
        actionId = actionId,
      )
    }
  }

  /**
   * The context a package-manager action is updated and run against: this target's interpreter's dependency file.
   *
   * Never the file the editor happens to show. The rows act on the interpreter the widget speaks for, and an action
   * taking its file from the editor would write to an unrelated one — conda's "export to environment.yml" over an open
   * `pyproject.toml`. `null` when the interpreter has no dependency file, which is a statement rather than a gap: no
   * row of this group applies to such an interpreter, so none is offered.
   */
  private suspend fun EvoTarget.dependencyFileContext(): DataContext? {
    val project = workspace.project
    val interpreter = pyProject.interpreter ?: return null
    val file = PythonPackageManager.forPythonInterpreter(interpreter).getRootDependenciesFile()?.virtualFile ?: return null
    return readAction {
      // PythonPackageManagerAction.actionPerformed bails out without a PSI file (it restarts the daemon on it).
      val psiFile = PsiManager.getInstance(project).findFile(file)
      SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.VIRTUAL_FILE, file)
        .apply { if (psiFile != null) add(CommonDataKeys.PSI_FILE, psiFile) }.build()
    }
  }

  /**
   * Fills each add-new section's flow from the owning [provider].
   *
   * A provider with nothing to offer for a section (no usable Python versions, say) returns `null` and the section keeps
   * the frontend's plain "add new" row.
   */
  private suspend fun withProviderAddNewEnv(
    result: EvoLoadResultDto,
    provider: PyEvoEnvironmentProvider,
    context: EvoToolContext,
  ): EvoLoadResultDto {
    if (result !is EvoLoadResultDto.Ok) return result
    return result.copy(sections = result.sections.map { section ->
      if (!section.addNew) section else section.copy(addNewEnv = provider.addNewEnvSpec(context, section) ?: section.addNewEnv)
    })
  }

  /**
   * Marks the rows this node offers to rebuild, and says what each may be rebuilt on.
   *
   * The core rules out only what it can judge without knowing any tool: a row that stands for no environment yet, and a
   * row another tool owns — such a row is disabled here, and a node that refuses to *select* an environment must not
   * destroy it either.
   *
   * Whether the environment is the project's own to destroy is left to the provider, because only it can tell. The test
   * used to live here as "inside the project directory", which read a hatch environment in hatch's own data dir, a
   * poetry cache environment and a pipenv environment as somebody else's — though each is built for one project and
   * shared with nothing. A provider that keeps no record of its own
   * uses [com.intellij.python.sdk.backend.evolution.ownedEnvDirOf] for the same judgement.
   *
   * The node the user acts on is the tool that acts, a row another tool made included. Rebuilding uv's `.venv` from the
   * Poetry node yields a Poetry environment, the same one that node's "add new" would have made — so the tool follows
   * the node, exactly as every other row on it does. What changes is the environment's manager, which is why the
   * frontend says so before anything is destroyed.
   *
   * Such a row stays disabled for *selection*: adopting it here would type its SDK to a tool that does not manage it.
   * Rebuilding is the opposite — it makes the environment this node's own.
   */
  private suspend fun withRecreate(
    result: EvoLoadResultDto,
    provider: PyEvoEnvironmentProvider,
    context: EvoToolContext,
  ): EvoLoadResultDto {
    if (result !is EvoLoadResultDto.Ok) return result
    return result.copy(sections = result.sections.map { section ->
      section.copy(leaves = section.leaves.map { leaf ->
        if (leaf.action !is EvoRowAction.Select) leaf
        else leaf.copy(recreate = provider.recreateSpecFor(context, leaf))
      })
    })
  }

  /**
   * The environment in use, and what its own tool could rebuild it on.
   *
   * The leaf is built here rather than found: the "Current Environment" section shows no environment row, so there is
   * none to read a rebuild off. What a provider is asked is still the question a row asks — an existing environment at
   * a known path — so the same [PyEvoEnvironmentProvider.recreateSpecFor] answers it, ownership gate included. A
   * provider that will not rebuild this environment returns null, and the widget reports the action as unavailable.
   */
  override suspend fun currentEnvironmentRecreate(projectId: ProjectId, pyProjectKey: String, traceId: String): EvoCurrentRecreateDto? {
    val target = resolveTarget(projectId, pyProjectKey) ?: return null
    val interpreter = target.pyProject.interpreter ?: return null
    // Each "no" below is logged, because the user is shown one line saying the environment cannot be rebuilt and the
    // reasons are not alike: an interpreter no node owns, a remote one, and a tool that declined all read the same.
    val binary = interpreter.detectedEnvironment?.pythonBinaryPath
                 ?: return null.also { LOG.info("Evo: no rebuild for $interpreter, which has no interpreter path") }
    val nodeId =
      providers.nodeIdFor(interpreter) ?: return null.also { LOG.info("Evo: no rebuild for $binary, whose flavor no node claims") }
    val (provider, context) = toolContextFor(nodeId, target, eelFileSystem(target.workspace)) ?: return null
    val title = interpreter.asItem().shortName
    // Asked in the tool's own coroutine, so whatever it runs to answer — uv listing its Pythons, hatch its environments
    // — is reported under that tool rather than beside the widget's tree.
    val envRef = interpreter.ref.envRef
    val leaf = provider.evoEnvLeaf(title = title, pythonBinary = binary, envRef = envRef)
    val spec = toolScope(target.workspace.project, traceId, nodeId, provider.label).async {
      provider.recreateSpecFor(context, leaf)
    }.await() ?: return null.also { LOG.info("Evo: $nodeId offered no rebuild for the environment at $binary") }
    val ref = (leaf.action as? EvoRowAction.Select)?.ref ?: return null
    return EvoCurrentRecreateDto(nodeId = nodeId, interpreterRef = ref, title = title, recreate = spec)
  }

  override suspend fun resolveInterpreterVersion(
    projectId: ProjectId,
    pyProjectKey: String,
    nodeId: String,
    homePath: String,
    traceId: String,
  ): String? {
    val project = projectId.findProjectOrNull() ?: return null
    val binary = homePath.toNioPathOrNull() ?: return null
    // An environment that already wrote its version down is read, not run — see [PythonEnvironment.version]. That is
    // most rows of most nodes, and every one of them used to cost a `python --version` of its own.
    val environment = withContext(Dispatchers.IO) { binary.detectPythonEnvironment().successOrNull } ?: return null
    environment.version?.let { return it }
    // Detect the version in the tool's own coroutine (the same one that listed its envs), so it appears under that tool.
    return toolScope(project, traceId, nodeId, providerLabel(nodeId)).async {
      // Nothing was written down, so this runs the interpreter rather than only asking it for a version. A python that
      // answers `--version` and then fails to run is reported as broken here, instead of showing a version for
      // something unusable.
      val info = environment.getPythonInfo().getOrNull() ?: return@async null
      // The reported patch version when the probe captured one; otherwise the level it parsed, never a second probe.
      info.version ?: info.languageLevel.toPythonVersion()
    }.await()
  }

  override suspend fun addInterpreter(projectId: ProjectId, pyProjectKey: String, nodeId: String): EvoSelectResultDto {
    val pyProject = resolveTarget(projectId, pyProjectKey)?.pyProject?.pyProject
                    ?: return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.pyproject.not.found", pyProjectKey))
    val presenter = PythonAddLocalInterpreterPresenter(
      moduleOrProject = pyProject.asModuleOrProject,
      errorSink = ErrorSink(),
      bestGuessCreateSdkInfo = CompletableDeferred(value = null),
    )
    // Open the v2 Add-Interpreter dialog on the EDT, preselecting the clicked tool's manager. On OK the presenter
    // creates the SDK and associates it with the module (PythonAddEnvironment.setupSdk), and the widget refreshes
    // on the resulting rootsChanged — no explicit refresh needed here.
    withContext(Dispatchers.EDT) {
      PythonAddLocalInterpreterDialog(presenter, nodeIdToManager(nodeId)).show()
    }
    return EvoSelectResultDto.Ok
  }

  override suspend fun performNodeAction(projectId: ProjectId, pyProjectKey: String, nodeId: String, actionId: String): EvoSelectResultDto {
    val target =
      resolveTarget(projectId, pyProjectKey) ?: return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.pyproject.not.found",
                                                                                                    pyProjectKey))
    val project = target.workspace.project
    // A package-manager row: its actionId is the platform action's own id, and it is run against the same dependency
    // file it was gated on — never the editor's, which is unrelated to the interpreter the row acts for.
    if (nodeId == EvoNodeIds.PACKAGE_MANAGER) return target.performPackageManagerAction(actionId)
    if (nodeId == EvoNodeIds.ADVANCED && actionId.startsWith(AdvancedEvoNode.EXTRA_ACTION_ID_PREFIX)) {
      return performExtraAddInterpreterAction(project, actionId.removePrefix(AdvancedEvoNode.EXTRA_ACTION_ID_PREFIX))
    }
    // Only the "advanced" node (AdvancedEvoNode) exposes backend actions today; its actionId is the
    // index into collectAddInterpreterActions. Resolved after `project` so a malformed id is reported rather than
    // dropped — an unreported failure here would read as the action never having been clicked.
    val index = actionId.toIntOrNull()?.takeIf { nodeId == EvoNodeIds.ADVANCED } ?: run {
      PyEvoWidgetCollector.backendActionPerformed(project, evoNodeStats(nodeId), PyEvoWidgetCollector.Outcome.ERROR)
      return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.select.failed"))
    }
    val widgetScope = project.service<EvoWidgetTraceScope>().scope
    // Re-collect the same actions the node was built from and run the index-th one. The dialog of the action sets the
    // interpreter on the module, and the callback gives it to the rest of the workspace.
    val actions = collectAddInterpreterActions(target.pyProject.pyProject.asModuleOrProject) { interpreter ->
      // The callback may run inside a write action, and the setter does its own EDT write, so it runs on a background
      // coroutine. The widget does not read the snapshot back.
      widgetScope.launch {
        val result = target.workspace.setOnWorkspace(interpreter)
        if (result is com.jetbrains.python.Result.Failure) ErrorSink().emit(result.error, project)
      }
    }
    val action = actions.getOrNull(index) ?: run {
      PyEvoWidgetCollector.backendActionPerformed(project, evoNodeStats(nodeId), PyEvoWidgetCollector.Outcome.ERROR)
      return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.select.failed"))
    }
    withContext(Dispatchers.EDT) { action.createDialog()?.show() }
    PyEvoWidgetCollector.backendActionPerformed(project, evoNodeStats(nodeId), PyEvoWidgetCollector.Outcome.OK)
    return EvoSelectResultDto.Ok
  }

  /**
   * Runs the `PythonPackageManagerActions` row [actionId] on this target's dependency file.
   *
   * The action is updated once more before it is performed, against the same context
   * [dependencyFileContext] built to gate it: the row was drawn when the popup was built, and the project may have
   * moved on since. An action that no longer applies is reported as a failure rather than run on a stale answer.
   *
   * The action itself does its own background work — `PythonPackageManagerAction.actionPerformed` launches a coroutine
   * — so this returns as soon as it has been dispatched, exactly as the "advanced" branch returns once its dialog has
   * been shown.
   */
  private suspend fun EvoTarget.performPackageManagerAction(actionId: String): EvoSelectResultDto {
    val project = workspace.project
    val stats = evoNodeStats(EvoNodeIds.PACKAGE_MANAGER)
    fun failed(): EvoSelectResultDto {
      PyEvoWidgetCollector.backendActionPerformed(project, stats, PyEvoWidgetCollector.Outcome.ERROR)
      return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.select.failed"))
    }

    val action = ActionUtil.getAction(actionId) ?: return failed()
    val context = dependencyFileContext() ?: return failed()
    val presentation = action.templatePresentation.clone()
    val event = AnActionEvent.createEvent(context, presentation, ActionPlaces.POPUP, ActionUiKind.POPUP, null)
    readAction { ActionUtil.updateAction(action, event) }
    if (!presentation.isVisible || !presentation.isEnabled) return failed()
    withContext(Dispatchers.EDT) { ActionUtil.performAction(action, event) }
    PyEvoWidgetCollector.backendActionPerformed(project, stats, PyEvoWidgetCollector.Outcome.OK)
    return EvoSelectResultDto.Ok
  }

  private suspend fun performExtraAddInterpreterAction(project: Project, actionId: String): EvoSelectResultDto {
    val stats = evoNodeStats(EvoNodeIds.ADVANCED)
    fun failed(): EvoSelectResultDto {
      PyEvoWidgetCollector.backendActionPerformed(project, stats, PyEvoWidgetCollector.Outcome.ERROR)
      return EvoSelectResultDto.Error(PySdkBundle.message("evolution.error.select.failed"))
    }

    val action = collectExtraAddInterpreterActions().firstOrNull { ActionManager.getInstance().getId(it) == actionId } ?: return failed()
    val event = AdvancedEvoNode.createExtraActionEvent(project, action)
    if (!event.presentation.isVisible || !event.presentation.isEnabled) return failed()
    withContext(Dispatchers.EDT) { ActionUtil.performAction(action, event) }
    PyEvoWidgetCollector.backendActionPerformed(project, stats, PyEvoWidgetCollector.Outcome.OK)
    return EvoSelectResultDto.Ok
  }

  /** Maps an Evo tool node id (provider `id`) to the v2 dialog's environment manager to preselect; null → dialog default. */
  private fun nodeIdToManager(nodeId: String): PythonSupportedEnvironmentManagers? =
    when (providers.firstOrNull { it.nodeId == nodeId }?.tool) {
      is PipPyTool -> PythonSupportedEnvironmentManagers.VIRTUALENV
      is CondaPyTool -> PythonSupportedEnvironmentManagers.CONDA
      is PoetryPyTool -> PythonSupportedEnvironmentManagers.POETRY
      is UvPyTool -> PythonSupportedEnvironmentManagers.UV
      is HatchPyTool -> PythonSupportedEnvironmentManagers.HATCH
      else -> null
    }

  /**
   * Base dirs to scan for virtualenvs — the widget's working dir, i.e. the workspace root's for a member (a
   * settings-backed list later). A nested member's own directory is still reached by the walk, since [excludedRoots]
   * keeps it out of the exclusions.
   */
  private fun baseDirs(workspace: EvoWorkspace): List<Path> = listOf(workspace.baseDir)

  /** Base dirs of *other* python modules, so discovery does not descend into inner/sibling modules. */
  private suspend fun excludedRoots(target: EvoTarget): Set<Path> {
    // Ours are the module's own dir and the workspace root we scan from — neither may exclude itself from the walk.
    val own = setOf(target.pyProject.pyProject.baseDir, target.workspace.baseDir)
    return target.workspace.project.pythonProjectBaseDirs() - own
  }

  private suspend fun eelFileSystem(workspace: EvoWorkspace): EelFileSystem = workspace.baseDir.toEelFileSystem()

  /**
   * The provider of the node [nodeId], paired with the context its tool-owned operations run in.
   *
   * `null` when no provider claims the id — an unknown or no-longer-available tool, which every caller treats as "no
   * tool logic for this", falling back to the central arm or a generic SDK.
   */
  private fun toolContextFor(
    nodeId: String,
    target: EvoTarget,
    fileSystem: EelFileSystem,
  ): Pair<PyEvoEnvironmentProvider, EvoToolContext>? {
    val provider = providers.firstOrNull { it.nodeId == nodeId } ?: return null
    return provider to target.toolContext(fileSystem)
  }

  /** The context a tool-owned operation on this target runs in. */
  private fun EvoTarget.toolContext(fileSystem: EelFileSystem): EvoToolContext =
    EvoToolContext(workspace, pyProject, fileSystem, ErrorSink()) { envSpecifiers ->
      systemPythonOptions(workspace.baseDir, fileSystem, envSpecifiers)
    }

  /**
   * The target [pyProjectKey] addresses: the project itself, and the workspace it belongs to.
   *
   * Both, because a project states nothing about its workspace — [EvoWorkspace] owns its members — while every
   * directory the widget works in is the workspace root's.
   *
   * A lookup, not a computation — [EvoPyProjectModel] holds the whole structure per project-model generation, so this
   * costs nothing per call even though every entry point starts here.
   */
  private suspend fun resolveTarget(projectId: ProjectId, pyProjectKey: String): EvoTarget? {
    val snapshot = projectId.findProjectOrNull()?.let { EvoPyProjectModel.getInstance(it) }?.snapshot() ?: return null
    // `forKey` states the rule, disposed module included, so the workspace is found by the instance it answers.
    val pyProject = snapshot.forKey(pyProjectKey) ?: return null
    val workspace = snapshot.workspaceOf(pyProject) ?: return null
    return EvoTarget(workspace, pyProject)
  }
}

/**
 * What an entry point resolves a `pyProjectKey` to: the [pyProject] the widget addresses, and the [workspace] a tool
 * acts on.
 *
 * A pair and not one of the two, because they answer different questions and neither states the other: the module a
 * setup option is resolved for is the project's, and every directory a tool runs in is the workspace's.
 */
private data class EvoTarget(val workspace: EvoWorkspace, val pyProject: EvoPyProject)

/** Whether the widget offers the tools and their actions for this target — see [areToolsEnabledFor]. */
private val EvoTarget.toolsEnabled: Boolean
  get() = areToolsEnabledFor(pyProject.pyProject.eelDescriptor)

/** Owns the project-level parent scope for the widget's per-tree root coroutines, so they are never unparented. */
@Service(Service.Level.PROJECT)
private class EvoWidgetTraceScope(val scope: CoroutineScope)
