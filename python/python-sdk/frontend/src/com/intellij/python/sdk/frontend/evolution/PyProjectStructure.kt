package com.intellij.python.sdk.frontend.evolution

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.EvoPyStructureDto
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.NonNls

/**
 * The `PyProject` that the interpreter popup and the widget speak for: the one owning [file], falling back to the project's own.
 *
 * A file that belongs to a module speaks for that module's `PyProject` and for nothing else — so in a mixed project a
 * Java file leaves the widget hidden rather than borrowing an unrelated interpreter.
 *
 * The fallback covers a file that belongs to no module — one dragged in from outside the project, a scratch — and the
 * case of no file being focused at all. Without it the widget vanished until a module's file was focused again, and
 * the interpreter could be neither seen nor switched (PY-90708). It applies whenever the project *is* a Python
 * project, i.e. whenever a `PyProject` is rooted at the project's base dir: in PyCharm that is always (a plain Python
 * module is kept at the project root even with no `pyproject.toml` declaring one), and in IDEA exactly when the
 * project root really is Python — which is what the widget used to approximate with a PyCharm-only check.
 *
 * The backend states the same rule in `EvoPyProjectModel.Snapshot.forFile`, which every backend surface reads.
 * This copy exists because the frontend holds [EvoPyProjectDto] and not `EvoPyProject`. Change the two together: a
 * surface that answers on its own rule names an interpreter another surface does not (PY-90174).
 *
 * Where there is a module model, it is the authority: a file in no module, also a file in an excluded root, takes
 * the fallback, as in `Snapshot.forFile`. A JetBrains Client and JetBrains Focus have no module model,
 * their silence is no answer, and the question goes to the content roots the backend sent — [pyProjectForPath], which
 * states that rule and is where a unit test reaches it (PY-94235).
 */
@RequiresReadLock
internal fun forFile(project: Project, structure: Structure, file: VirtualFile?): EvoPyProjectDto? {
  file ?: return structure.main
  val modules = ModuleManager.getInstance(project).modules
  if (modules.isEmpty()) return structure.ofPath(file.path) ?: structure.main
  val module = modules.firstOrNull { it.moduleContentScope.contains(file) } ?: return structure.main
  return structure.of(module)
}

/**
 * The project's Python structure, as the backend pushes it: every `PyProject` that exists, which one is the project's
 * own, and how they group into tool workspaces.
 */
internal class Structure(private val dto: EvoPyStructureDto) {
  private val byKey: Map<String, EvoPyProjectDto> = dto.projects.associateBy { it.key }

  /** The generation of the backend structure, see [EvoPyStructureDto.generation]. */
  val generation: Long get() = dto.generation

  /** The `PyProject` rooted at the project's own base dir; `null` when the project root is not a Python one. */
  val main: EvoPyProjectDto? = dto.projects.firstOrNull { it.isMain }

  /** The `PyProject` whose roots hold [path], by the content roots the backend sent, see [pyProjectForPath]. */
  fun ofPath(path: @NonNls String): EvoPyProjectDto? = pyProjectForPath(dto.projects, path)

  /**
   * The `PyProject` that resides on [module], by its content roots: the key of a `PyProject` is a content root of its
   * module. `null` for a module without a `PyProject`, such as a Java module.
   */
  fun of(module: Module): EvoPyProjectDto? = ModuleRootManager.getInstance(module).contentRoots.firstNotNullOfOrNull { byKey[it.path] }

  /** The `PyProject` with [key], see [EvoPyProjectDto.key]. */
  fun ofKey(key: @NonNls String): EvoPyProjectDto? = byKey[key]

  /** Display name of the workspace [target] takes part in, or `null` when it is standalone. */
  fun workspaceRootName(target: EvoPyProjectDto): String? = target.workspaceRootKey?.let { byKey[it] }?.name

  /**
   * The project the widget asks about on [target]'s behalf: the root of the workspace it takes part in, or itself
   * when it is standalone. A workspace has one interpreter, so one member can answer for all.
   */
  fun askedProjectOf(target: EvoPyProjectDto): String = target.workspaceRootKey?.takeIf { it in byKey } ?: target.key

  /**
   * The key the interpreter of [target] is asked under: its interpreter, or the asked project when it has none.
   *
   * A ref such as `native:uv:.venv` is relative to the asked project, so the key holds both. The members of a workspace
   * share the key, so a switch between them asks nothing again (PY-90174).
   */
  fun dataKeyOf(target: EvoPyProjectDto): String {
    val askedProject = askedProjectOf(target)
    return target.interpreterRef?.let { "interpreter:$askedProject:$it" } ?: askedProject
  }
}
