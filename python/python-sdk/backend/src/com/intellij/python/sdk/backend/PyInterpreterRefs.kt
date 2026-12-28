// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.backend

import com.intellij.execution.Platform
import com.intellij.execution.target.TargetEnvironmentConfiguration
import com.intellij.execution.target.TargetEnvironmentsManager
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.common.FusId
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.FileSystemFactory
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.toFileSystem
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor
import com.jetbrains.python.target.PyTargetAwareAdditionalData
import com.jetbrains.python.venvReader.VirtualEnvReader
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/** The installed tool with this id, or `null` when its plugin is not loaded. */
@ApiStatus.Internal
fun FusId.tool(): PyTool? = PyTool.findByPackageName(value)

/**
 * The ref of [sdk], or `null` when [sdk] is not a Python SDK, or has no home path or target configuration. The
 * flavor of [sdk] names its manager and its env ref, see [PythonSdkFlavor.getManagerId]. A flavor no tool manages, such
 * as a system interpreter or a plain venv, has the `pip` manager.
 */
@ApiStatus.Internal
fun interpreterRefOf(sdk: Sdk): PyInterpreterRef? {
  val data = sdk.sdkAdditionalData as? PythonSdkAdditionalData ?: return null
  val homePath = pathEnvRef(sdk) ?: return null
  val (mode, binary) = when (data) {
    is PyTargetAwareAdditionalData ->
      PyInterpreterRef.Mode.Target(data.targetEnvironmentConfiguration?.uuid ?: return null) to PathHolder.Target(homePath)
    else -> PyInterpreterRef.Mode.Native to PathHolder.Eel(homePath.toNioPathOrNull() ?: return null)
  }
  return interpreterRefOf(binary, data, mode)
}

/**
 * The ref in [mode] of the environment at [pythonBinary] with the SDK data [data]: its flavor names the manager.
 * The env ref is the one the tool gives, see [PythonSdkFlavor.toolEnvRefOf], else the binary path relative to the
 * project directory of [data], see [pathEnvRef]. For a caller that has no SDK yet, such as a create flow.
 */
@ApiStatus.Internal
fun interpreterRefOf(pythonBinary: PathHolder, data: PythonSdkAdditionalData, mode: PyInterpreterRef.Mode): PyInterpreterRef =
  PyInterpreterRef(
    mode,
    data.flavor.manager,
    data.flavorAndData.toolEnvRefOf(pythonBinary) ?: pathEnvRef(pythonBinary, projectDirOf(data)),
  )

/**
 * The base directory of the `PyProject` that [data] belongs to: its associated path, else its working directory. It
 * is a local path, also for a target SDK. `null` when [data] has neither.
 */
@ApiStatus.Internal
fun projectDirOf(data: PythonSdkAdditionalData): Path? =
  data.associatedModulePath?.takeIf { it.isNotBlank() }?.toNioPathOrNull()
  ?: data.workingDirectory.takeIf { data.hasValidWorkingDirectory() }

/** The [FusId] value of [PIP_MANAGER], for Java, which cannot use the value class. */
@ApiStatus.Internal
const val PIP_MANAGER_ID: String = "pip"

/** The manager of an environment no tool manages, such as a system interpreter or a plain venv. */
@ApiStatus.Internal
val PIP_MANAGER: FusId = FusId(PIP_MANAGER_ID)

/** The tool that manages the environments of this flavor, see [PythonSdkFlavor.getManagerId]. */
@get:ApiStatus.Internal
val PythonSdkFlavor<*>.manager: FusId
  get() = FusId(managerId)

/**
 * The env ref of an environment for a manager that names it by its path. A local path is normalized, so the
 * [Sdk.getHomePath] of an SDK and a [PathHolder] give one env ref for one file.
 *
 * [pythonHome] is the root of a virtual environment whose standard binary is [pythonBinary], when the caller knows it,
 * see [venvHomeOf]. Then the env ref is that root: relative to [projectDir] when both are on one root of the file system,
 * also with `..`, such as `../.venv`, and absolute on another root, such as another drive. The location then stays the
 * same when the project and its environment move together, and on Windows and Unix, where the binary paths differ.
 *
 * Without [pythonHome], a local binary inside [projectDir] gives its Python home relative to [projectDir], such as
 * `.venv`, and any other binary, such as a system interpreter, gives its absolute path. A path on a target is always
 * absolute: [projectDir] is a local path, and the project directory on the target is not known.
 * [FileSystem.resolveEnvRef] reads each of these forms.
 */
@ApiStatus.Internal
fun pathEnvRef(pythonBinary: PathHolder, projectDir: Path?, pythonHome: Path? = null): PyEnvRef = PyEnvRef(when (pythonBinary) {
  is PathHolder.Eel -> {
    val path = pythonBinary.path.normalize()
    val base = projectDir?.normalize()
    val home = pythonHome?.normalize()
    when {
      home != null && base != null && home.root == base.root && home != base -> base.relativize(home).invariantSeparatorsPathString
      home != null -> home.toString()
      else -> {
        val binaryHome = path.resolvePythonHome()
        if (base != null && path.isAbsolute && binaryHome.startsWith(base) && binaryHome != base) base.relativize(binaryHome).invariantSeparatorsPathString
        else path.toString()
      }
    }
  }
  is PathHolder.Target -> pythonBinary.pathString
})

/** The start of an env ref that is a path relative to the home directory of the user, such as `~/.virtualenvs/app`. */
@ApiStatus.Internal
const val USER_HOME_ENV_REF_PREFIX: String = "~/"

/** Whether only the home directory of the user on the target tells the path of this ref, see [USER_HOME_ENV_REF_PREFIX]. */
@get:ApiStatus.Internal
val PyInterpreterRef.needsTargetHome: Boolean
  get() = mode is PyInterpreterRef.Mode.Target && envRef.value.startsWith(USER_HOME_ENV_REF_PREFIX)

private const val TARGET_BINARY_IN_VENV = "/bin/python"

/**
 * [portablePathEnvRef] for [binary], an absolute path on a target whose user has the home directory [userHome]. A target
 * is always Unix. It reads only the text: the root of an environment names its standard binary `bin/python`, and any
 * other binary keeps its name. The project directory on a target is not known, so no form is relative to it.
 */
@ApiStatus.Internal
fun portableTargetEnvRef(binary: String, userHome: String): PyEnvRef {
  val home = userHome.trimEnd('/')
  if (home.isEmpty() || !binary.startsWith("$home/")) return PyEnvRef(binary)
  val inHome = binary.removePrefix("$home/")
  val root = inHome.removeSuffix(TARGET_BINARY_IN_VENV)
  return PyEnvRef(USER_HOME_ENV_REF_PREFIX + if (root == inHome || isInBin(root)) inHome else root)
}

/** The absolute path of the binary that [envRef], a form of [portableTargetEnvRef], names for the user with [userHome]. */
@ApiStatus.Internal
fun resolveTargetHomeEnvRef(envRef: PyEnvRef, userHome: String): String {
  val inHome = envRef.value.removePrefix(USER_HOME_ENV_REF_PREFIX)
  return userHome.trimEnd('/') + "/" + inHome + if (isInBin(inHome)) "" else TARGET_BINARY_IN_VENV
}

private fun isInBin(path: String): Boolean = path.substringBeforeLast('/', "").substringAfterLast('/') == "bin"

/**
 * The env ref that an interpreter entry stores for the environment at [path], the root or the Python binary of an
 * environment. Users share the entry, so the text depends on the place of the project and on the user as little as it can:
 * - `.venv` or `../.venv`, relative to [projectDir], for a virtual environment inside the project or near it. Near means
 *   that their closest common parent is neither the root of the file system nor [userHome] or a parent of it.
 * - `~/.virtualenvs/app`, relative to [userHome], for any other environment under [userHome].
 * - The absolute path otherwise.
 *
 * A virtual environment is named by its root, see [venvHomeOf], and any other binary by its path. The separator is `/`
 * on every OS. [FileSystem.resolveEnvRef] reads each form. Reads the file system.
 */
@ApiStatus.Internal
@RequiresBackgroundThread
fun portablePathEnvRef(path: Path, projectDir: Path, userHome: Path): PyEnvRef {
  val venvRoot = if (path.isDirectory()) path else venvHomeOf(path)
  val named = venvRoot ?: path
  return PyEnvRef(when {
    venvRoot != null && venvRoot != projectDir && isNear(venvRoot, projectDir, userHome) -> projectDir.relativize(venvRoot).invariantSeparatorsPathString
    named.startsWith(userHome) && named != userHome -> USER_HOME_ENV_REF_PREFIX + userHome.relativize(named).invariantSeparatorsPathString
    else -> path.invariantSeparatorsPathString
  })
}

private fun isNear(venvRoot: Path, projectDir: Path, userHome: Path): Boolean {
  if (venvRoot.startsWith(projectDir)) return true
  val common = generateSequence(projectDir) { it.parent }.firstOrNull { venvRoot.startsWith(it) } ?: return false
  return common != common.root && !userHome.startsWith(common)
}

/**
 * The root of the virtual environment whose standard binary is [pythonBinary], or `null` for any other binary: a system
 * interpreter, or a binary that the user chose in a virtual environment, such as `python3.12`. A virtual environment has
 * a `pyvenv.cfg` in its root. Reads the file system.
 */
@ApiStatus.Internal
@RequiresBackgroundThread
fun venvHomeOf(pythonBinary: Path): Path? {
  val reader = VirtualEnvReader()
  val binary = pythonBinary.normalize()
  val root = reader.getVenvRoot(binary) ?: return null
  if (!root.resolve("pyvenv.cfg").isRegularFile()) return null
  return root.takeIf { reader.findPythonInPythonRoot(it)?.normalize() == binary }
}

/**
 * The Python home that a relative [envRef] names in the project at [projectDir], whether or not it exists yet.
 * `null` for an absolute [envRef], which is a binary and not a home, and for one relative to the home directory of the
 * user, see [USER_HOME_ENV_REF_PREFIX]. See [pathEnvRef].
 */
@ApiStatus.Internal
fun resolveHomeEnvRef(projectDir: Path, envRef: PyEnvRef): Path? {
  if (envRef.value.startsWith(USER_HOME_ENV_REF_PREFIX)) return null
  val path = envRef.value.toNioPathOrNull()?.takeUnless { it.isAbsolute } ?: return null
  return projectDir.resolve(path).normalize()
}

/**
 * The Python home of this binary: the parent of `bin` (or `Scripts` on Windows), else the parent directory. It reads
 * only the path, so any thread can call it. A target is always Unix, as in the target [FileSystem].
 */
@ApiStatus.Internal
fun PathHolder.resolvePythonHome(): PathHolder = when (this) {
  is PathHolder.Eel -> PathHolder.Eel(path.resolvePythonHome())
  is PathHolder.Target -> PathHolder.Target(VirtualEnvReader().resolvePythonHomeFromBinaryOrDir(pathString, Platform.UNIX))
}

/** The last segment of this path, such as `.venv` for `/app/.venv`. */
@get:ApiStatus.Internal
val PathHolder.fileName: String
  get() = when (this) {
    is PathHolder.Eel -> path.fileName?.toString().orEmpty()
    is PathHolder.Target -> pathString.trimEnd('/').substringAfterLast('/')
  }

/** [pathEnvRef] for the home path of [sdk], or `null` when [sdk] has none. */
@ApiStatus.Internal
fun pathEnvRef(sdk: Sdk): String? {
  val homePath = sdk.homePath?.takeIf { it.isNotEmpty() } ?: return null
  if (sdk.sdkAdditionalData is PyTargetAwareAdditionalData) return homePath
  return homePath.toNioPathOrNull()?.normalize()?.toString() ?: homePath
}

/**
 * The file system of the machine this ref names, for [project]: the Eel machine of the project for
 * [PyInterpreterRef.Mode.Native], and the registered target for [PyInterpreterRef.Mode.Target]. `null` when no
 * target of [project] has the id of the ref, see [registerTarget].
 */
@ApiStatus.Internal
suspend fun PyInterpreterRef.fileSystem(project: Project): FileSystem<*>? = when (val mode = mode) {
  PyInterpreterRef.Mode.Native -> project.getEelDescriptor().toEelApi().toFileSystem()
  is PyInterpreterRef.Mode.Target -> findTarget(project, mode.targetId)?.let { FileSystemFactory.getInstance().create(it) }
}

/** The target of [project] with the id [targetId], or `null` when [project] has none. See [registerTarget]. */
@ApiStatus.Internal
fun findTarget(project: Project, targetId: String): TargetEnvironmentConfiguration? =
  TargetEnvironmentsManager.getInstance(project).targets.resolvedConfigs().firstOrNull { it.uuid == targetId }

/**
 * Registers a copy of [target] in the targets of [project], so a [PyInterpreterRef] can name it by its id. A target
 * stores no credentials there: the IDE keeps them in its credential store.
 *
 * The copy has the id of [target] and no language runtimes. A target of a Python SDK carries a
 * [com.jetbrains.python.target.PythonLanguageRuntimeConfiguration], which the targets of a project cannot store.
 */
@ApiStatus.Internal
fun registerTarget(project: Project, target: TargetEnvironmentConfiguration) {
  if (findTarget(project, target.uuid) != null) return
  addTargetCopy(project, target)
}

/**
 * Replaces the target of [project] with the id of [target] by a copy of [target], after the user edited it. It registers
 * the copy when [project] has no such target, see [registerTarget].
 */
@ApiStatus.Internal
fun replaceTarget(project: Project, target: TargetEnvironmentConfiguration) {
  val manager = TargetEnvironmentsManager.getInstance(project)
  val stored = findTarget(project, target.uuid)
  if (stored === target) return
  stored?.let { manager.removeTarget(it) }
  addTargetCopy(project, target)
  PythonInterpreterRecords.getInstance(project).forgetBinariesOn(target.uuid)
  project.serviceIfCreated<PythonInterpreterRegistry>()?.store?.forgetMissingOn(target.uuid)
}

private fun addTargetCopy(project: Project, target: TargetEnvironmentConfiguration) {
  val state = TargetEnvironmentsManager.OneTargetState().apply {
    loadFromConfiguration(target)
    uuid = target.uuid
  }
  val copy = state.toTargetConfiguration() ?: return
  TargetEnvironmentsManager.getInstance(project).addTarget(copy)
}
