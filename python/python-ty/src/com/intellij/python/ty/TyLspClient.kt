package com.intellij.python.ty

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.api.customization.LspGoToDefinitionCustomizer
import com.intellij.platform.lsp.api.customization.LspGoToDefinitionDisabled
import com.intellij.platform.lsp.api.customization.LspGoToDefinitionSupport
import com.intellij.python.lsp.core.PyLspTool
import com.intellij.python.lsp.core.PyLspToolCustomization
import com.intellij.python.lsp.core.PyLspToolDescriptor
import com.intellij.python.lsp.core.PyLspToolIntegrationProvider
import com.intellij.python.lsp.core.PyLspToolSettings
import com.intellij.python.lsp.core.pyLspAttachedDescriptor
import com.intellij.python.lsp.core.pyLspProjectsToServeWith
import com.intellij.python.sdk.backend.NativePythonInterpreter
import com.jetbrains.python.project.PyProject
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.WorkspaceFoldersChangeEvent
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.nio.file.Path

/** The configuration section ty asks for; see `Session::request_uninitialized_workspace_folder_configurations`. */
private const val TY_CONFIGURATION_SECTION = "ty"

class TyLspIntegrationProvider : PyLspToolIntegrationProvider() {
  override fun getDescriptor(pyProject: PyProject): PyLspToolDescriptor = tyDescriptor(pyProject)

  override fun pyTool(project: Project): PyLspTool<*> = TyPyTool.getInstance()

  override val servesEveryModule: Boolean get() = true
}

/**
 * The descriptor to start ty with for [pyProject].
 *
 * ty keeps its settings for each workspace folder and resolves the environment against that
 * folder's root, so one server answers for every Python project of a multi-module project. A
 * Python project whose environment pins another ty version gets a server of its own, because one
 * server runs one binary. For a project of one served Python project the server answers for
 * [pyProject] alone.
 *
 * Each folder gets the interpreter of its own Python project, see [TyLspClientDescriptor.getWorkspaceConfiguration].
 */
internal fun tyDescriptor(pyProject: PyProject): TyLspClientDescriptor {
  val served = pyLspProjectsToServeWith(pyProject, TyPyTool.getInstance())
  val descriptor = TyLspClientDescriptor(served.first(), served)
  pyLspAttachedDescriptor(descriptor, TyLspIntegrationProvider::class.java)
  return descriptor
}

class TyLspClientDescriptor(
  pyProject: PyProject,
  servedProjects: List<PyProject> = listOf(pyProject),
) : PyLspToolDescriptor(pyProject, TyPyTool.getInstance(), servedProjects) {
  override fun lspArguments(): List<String> =
    listOf("server")

  override val usesSourceRoots: Boolean get() = true

  override val usesExcludedRoots: Boolean get() = true

  /** The path as ty sees it, so a root of a project in WSL or Docker is a POSIX path there. */
  override fun rootPathOf(file: VirtualFile): String = getFilePath(file)

  /**
   * The drive of the working directory of ty, or `null` when ty does not run on Windows. See [tyExcludePattern].
   *
   * It is the drive of the first content root, in lowercase as in the workspace folder URIs, see [getFileUri]. ty
   * takes the paths of a project from these URIs, and it matches a pattern case-sensitively. A root of a project in WSL
   * or Docker has no drive, and its ty runs there.
   */
  private val workingDrive: Char? by lazy {
    if (!SystemInfoRt.isWindows) null else roots.firstOrNull()?.let(::getFilePath)?.let(::windowsDriveOf)?.lowercaseChar()
  }

  override suspend fun resolveCommandLine(): GeneralCommandLine {
    val commandLine = super.resolveCommandLine()
    val drive = workingDrive ?: return commandLine
    return commandLine.withWorkingDirectory(Path.of("$drive:\\"))
  }

  // ty says "Please refer to the logs for more details" and writes the details, such as a project load error, to stderr.
  override val offerServerLogInNotifications: Boolean = true

  override fun createInitializationOptions(): Map<String, Any>? {
    // The platform builds these options on its connect pool thread, which holds no lock, so the roots
    // are read here. The `workspace/configuration` replies only reuse them, because they run on the
    // LSP listener thread, see [sourceRoots].
    runReadActionBlocking { refreshModuleRoots() }
    return tyClientOptions()
  }

  /**
   * The settings of one workspace folder: the [tyClientOptions] and the interpreter of the folder's Python project.
   *
   * The interpreter is the one that the Python project had when the server started, see [startedInterpreterOf]. A
   * new interpreter restarts the server, so the reply needs no lock and computes no interpreter.
   *
   * The interpreter goes out as `pythonExtension`, the option that the ty VS Code extension sends for the
   * interpreter selected in the editor. ty gives this option the lowest precedence. An `environment.python`
   * in a ty configuration wins over it, and so does the environment of a uv workspace.
   *
   * The option must not be in the initialization options. ty merges those into the settings of each
   * folder, and it panics on a `pythonExtension` in both.
   */
  override fun getWorkspaceConfiguration(item: ConfigurationItem): Map<String, Any>? {
    if (item.section != TY_CONFIGURATION_SECTION) return null
    val options = tyClientOptions()
    val interpreter = startedInterpreterOf(servedProjectForScope(item) ?: pyProject) ?: return options
    val pythonExtension = pythonExtensionOf(interpreter) ?: return options
    return options.orEmpty() + ("pythonExtension" to pythonExtension)
  }

  /**
   * [interpreter] as ty reads it in the `pythonExtension` option, or `null` when the VFS does not know its files.
   * ty then finds an environment itself. The lookup does not refresh the VFS.
   *
   * The descriptor translates both paths, so they name the interpreter as ty sees it in WSL or Docker too.
   * ty 0.0.37 and later read only `sysPrefix`. ty 0.0.36 and earlier also need `uri`, and they drop all the settings
   * of the folder without it. The Python version is left out, because these versions also need the patch version and
   * `sys.version` for it. ty reads the version from the environment.
   */
  private fun pythonExtensionOf(interpreter: NativePythonInterpreter): Map<String, Any>? {
    val fileManager = VirtualFileManager.getInstance()
    val executable = fileManager.findFileByNioPath(interpreter.pythonBinary) ?: return null
    val sysPrefix = interpreter.pythonHomePath?.let(fileManager::findFileByNioPath) ?: tySysPrefixOf(executable) ?: return null
    val executableInfo = mapOf("uri" to getFileUri(executable), "sysPrefix" to getFilePath(sysPrefix))
    return mapOf("activeEnvironment" to mapOf("executable" to executableInfo))
  }

  /**
   * ty's client options, as accepted by both the `initializationOptions` and the `workspace/configuration`
   * channel. These are the two ways ty reads settings. Nothing is sent when the user configured neither
   * kind of root, so a `ty.toml` stays in charge.
   *
   * `environment.root` is "the root paths of the project, used for finding first-party modules". It
   * replaces ty's own layout detection, so the content roots are appended to keep the project root
   * first-party the way ty's default does. `src.exclude`, in contrast, is appended to ty's defaults
   * such as `node_modules` and `.git`. Its patterns come from [tyExcludePattern], because for one pattern
   * that ty cannot parse it reports a failed project load and drops `src`, or all these options in older
   * versions.
   */
  private fun tyClientOptions(): Map<String, Any>? {
    val sourceRoots = sourceRoots()
    val excludePatterns = excludedRoots().mapNotNull { tyExcludePattern(it, workingDrive) }
    if (sourceRoots.isEmpty() && excludePatterns.isEmpty()) return null
    val configuration = buildMap<String, Any> {
      if (sourceRoots.isNotEmpty()) {
        val contentRoots = roots.map(::getFilePath)
        put("environment", mapOf("root" to (sourceRoots + contentRoots).distinct()))
      }
      if (excludePatterns.isNotEmpty()) {
        put("src", mapOf("exclude" to excludePatterns))
      }
    }
    return mapOf("configuration" to configuration)
  }

  /**
   * Computes the roots again, and tells ty only when they changed.
   *
   * ty has no `workspace/didChangeConfiguration` handler
   * ([ty#953](https://github.com/astral-sh/ty/issues/953)), so the notification pyrefly gets would be
   * ignored here. ty does re-request `workspace/configuration` for a workspace folder it does not know
   * yet, so re-adding the folder picks up the new roots without a restart of the process.
   *
   * The two notifications cannot be merged into one. ty processes all additions before the removals
   * within a single notification, which would leave the folder removed.
   *
   * ty does not report the re-read either ([ty#4463](https://github.com/astral-sh/ty/issues/4463)), so
   * the results the IDE already pulled stay stale until [LspClient.invalidateServerResults] drops them.
   */
  override suspend fun projectChangedAround(client: LspClient) {
    if (!readAction { refreshModuleRoots() }) return
    if (client.state != LspServerState.Running) return
    val folders = roots.map { WorkspaceFolder(getFileUri(it), it.name) }
    client.sendNotification {
      it.workspaceService.didChangeWorkspaceFolders(
        DidChangeWorkspaceFoldersParams(WorkspaceFoldersChangeEvent(emptyList(), folders)))
    }
    client.sendNotification {
      it.workspaceService.didChangeWorkspaceFolders(
        DidChangeWorkspaceFoldersParams(WorkspaceFoldersChangeEvent(folders, emptyList())))
    }
    // Everything the server already answered came from the old search path and stays cached until the
    // file changes, so ask for all of it again now that the push is on its way.
    client.invalidateServerResults()
  }

  override val toolConfig: PyLspToolSettings
    get() = project.service<TyConfiguration>()

  override val commandDescriptions: Map<String, String?> = mapOf(
    "ty.printDebugInformation" to "Print debug information",
  )

  override val textReplyCommands: Set<String> = setOf("ty.printDebugInformation")

  override val lspCustomization: PyLspToolCustomization = object : PyLspToolCustomization(toolConfig, pyTool, project) {
    // workaround for IJPL-228417. Without the Python PSI there is no second answer to conflict with.
    override val goToDefinitionCustomizer: LspGoToDefinitionCustomizer
      get() = if (isOnlyCodeInsight) LspGoToDefinitionSupport() else LspGoToDefinitionDisabled

    override val diagnosticsSupport: PyLspToolDiagnosticsSupport = object : PyLspToolDiagnosticsSupport() {
      override fun shouldAskServerForDiagnostics(file: VirtualFile): Boolean =
        super.shouldAskServerForDiagnostics(file) && !file.isJupyterNotebook()
    }
  }
}

private fun VirtualFile.isJupyterNotebook(): Boolean =
  extension.equals("ipynb", ignoreCase = true)

/**
 * The `sys.prefix` of the interpreter [executable], for an interpreter with no detected environment root.
 *
 * A Windows base installation and an interpreter whose detection failed have no such root.
 * A POSIX prefix keeps the interpreter in `bin`, and a virtual environment on Windows keeps it in `Scripts`.
 * A base installation on Windows keeps it in the prefix itself. The rule reads only the directory name, so
 * it also holds for an interpreter in WSL or Docker, whatever the OS of the IDE. An interpreter in any other
 * directory is taken as a base installation.
 */
@ApiStatus.Internal
@VisibleForTesting
fun tySysPrefixOf(executable: VirtualFile): VirtualFile? {
  val directory = executable.parent ?: return null
  return if (directory.name.lowercase() in PREFIX_SUBDIRECTORIES) directory.parent else directory
}

private val PREFIX_SUBDIRECTORIES: Set<String> = setOf("bin", "scripts")

/**
 * The `src.exclude` pattern of the excluded root at [path], or `null` when ty cannot name the root.
 *
 * ty parses the pattern as a portable glob. Only letters, digits, `_`, `-`, `.` and `/` stand for themselves there, and
 * two dots in a row read as a parent directory. A backslash escapes any other character, but not a separator, so a
 * POSIX name with a backslash in it cannot go out.
 *
 * ty reads a pattern that starts with `/` as absolute, and anchors any other one at its working directory, because a
 * client setting has no configuration file to anchor at. A Windows path starts with its drive, which no pattern can
 * name, so it goes out relative to the root of [workingDrive], where a ty on Windows starts. A path on another drive
 * cannot go out.
 */
@ApiStatus.Internal
@VisibleForTesting
fun tyExcludePattern(path: String, workingDrive: Char?): String? {
  val drive = windowsDriveOf(path)
  if (drive == null) {
    return if (path.startsWith('/') && '\\' !in path) escapedForTyGlob(path) else null
  }
  if (workingDrive == null || !drive.equals(workingDrive, ignoreCase = true)) return null
  return "./" + escapedForTyGlob(path.substring(3).replace('\\', '/'))
}

/** The drive letter of a Windows path such as `C:\a` or `C:/a`, or `null` for any other path. */
private fun windowsDriveOf(path: String): Char? =
  if (path.length >= 3 && path[0].lowercaseChar() in 'a'..'z' && path[1] == ':' && path[2] in "\\/") path[0] else null

/** [path] with a backslash before each character that a ty glob does not read as itself. */
private fun escapedForTyGlob(path: String): String {
  val escaped = StringBuilder()
  var index = 0
  while (index < path.length) {
    val codePoint = path.codePointAt(index)
    val next = index + Character.charCount(codePoint)
    val literal = Character.isLetterOrDigit(codePoint) || codePoint == '_'.code || codePoint == '-'.code || codePoint == '/'.code ||
                  codePoint == '.'.code && path.getOrNull(next) != '.'
    if (!literal) escaped.append('\\')
    escaped.appendCodePoint(codePoint)
    index = next
  }
  return escaped.toString()
}
