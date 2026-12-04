// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.uv.backend

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import com.intellij.platform.eel.EelDescriptor
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.sdk.backend.resolveExecutable
import com.intellij.python.pytools.backend.runtime.PyToolRuntime
import com.intellij.python.uv.backend.cli.uv.UvPythonEntry
import com.intellij.python.uv.backend.runtime.uvCli
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.getOrNull
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.FileSystemWithEel
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.eelDescriptor
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/**
 * How long a listing stands before uv is asked again. Short beside the ten minutes `SystemPythonService` caches for,
 * and long enough to cover one opening of the widget, which is what asks several times over.
 */
private const val CACHE_TTL_MS: Long = 30_000

/**
 * The Pythons uv knows about, and uv's own way to install one.
 *
 * Where uv is on the machine it sees more than the IDE's own scan does — the interpreters it manages, and the ones
 * every other installer left on the machine — and it answers in one process rather than one scan per source.
 *
 * uv sees a version manager only through its shims. A pyenv interpreter is reported as `~/.pyenv/shims/python3.12` and
 * never as the real `~/.pyenv/versions/3.12.1/bin/python3.12`, and versions pyenv holds but does not currently point at
 * are not reported at all. So this is a different set from the IDE's scan, not a superset of it.
 */
@ApiStatus.Internal
object UvSystemPythonService {
  /** True when uv can be run for [fileSystem]'s machine, which is what makes this service usable there at all. */
  suspend fun isAvailable(fileSystem: FileSystem<PathHolder.Eel>): Boolean = executableOrNull(fileSystem) != null

  /**
   * Everything `uv python list` reported for [baseDir], installed and downloadable alike.
   *
   * The uv node and the base-Python list of the widget build their rows from them. Shares the one listing, so asking
   * costs no process of its own.
   *
   * A failure carries the error of uv, for example a `required-version` in `pyproject.toml` that the installed uv does
   * not meet. A failure is not cached, so the next call asks uv again.
   */
  suspend fun listEntries(fileSystem: FileSystemWithEel, baseDir: Path): PyResult<List<UvPythonEntry>> =
    snapshot(fileSystem, baseDir).mapSuccess { it.entries }

  /**
   * Where uv installs the interpreters it manages, which is how one it installed is told from one it merely found.
   * `null` also when the listing failed, see [listEntries].
   */
  suspend fun uvPythonDir(fileSystem: FileSystemWithEel, baseDir: Path): Path? =
    snapshot(fileSystem, baseDir).getOrNull()?.uvPythonDir

  /**
   * Installs [target] with uv and returns the interpreter that landed.
   *
   * The path is read back from a fresh listing rather than guessed from `uv python dir`: uv decides the layout of what
   * it installs, and the listing is where it says so.
   */
  suspend fun installPython(fileSystem: FileSystemWithEel, baseDir: Path, target: String): PyResult<Path> {
    val runtime = runtimeOrNull(fileSystem, baseDir)
                  ?: return PyResult.localizedError(PyUvBundle.message("uv.system.python.executable.not.found"))
    runtime.uvCli().python().install(target).getOr { return it }
    // The listing this service holds was taken before the install and no longer describes the machine.
    invalidate()
    // Found again by the same request uv was given. A full identifier (`cpython-3.8.20-macos-aarch64-none`) names one
    // build and comes back as that one; a bare version (`3.8`) comes back as whichever build uv chose for it.
    val installed = listEntries(fileSystem, baseDir).getOr { return it }
                      .firstOrNull { it.path != null && (it.key == target || it.versionParts.languageLevel == target) }
                      ?.path
                    ?: return PyResult.localizedError(PyUvBundle.message("uv.system.python.not.installed", target))
    // uv gives the path in the form of its own machine, such as `/home/user/...` on WSL: parse it on that machine.
    return PyResult.success(fileSystem.parsePath(installed).getOr { return it }.path)
  }

  /** Drops what was listed, so the next question asks uv again. */
  fun invalidate() {
    snapshots.clear()
  }

  /**
   * What uv last said about [baseDir]'s machine, asking it again only when nothing recent is held.
   *
   * uv is asked once for all of it. Listing costs a third of a second — it walks the machine — while the widget builds
   * its base-Python list once per tool node, so four nodes opening together asked four times over, and each of those
   * asked twice more for the directory and for the downloadable versions. One answer, shared.
   *
   * The whole thing runs under one lock rather than a lock per project: it is the nodes opening at the same moment that
   * this exists to collapse, and letting them all through to find an empty cache would defeat it. The wait is one uv
   * call, which is what the first of them was going to pay anyway.
   *
   * [CACHE_TTL_MS] is short next to the ten minutes `SystemPythonService` holds the same kind of answer for, and an
   * install through this service clears it outright, so a version that arrives through the widget is never missed.
   *
   * A failure is not cached. The user can fix its cause, for example update uv, and the next open must see the fix.
   */
  private suspend fun snapshot(fileSystem: FileSystemWithEel, baseDir: Path): PyResult<Snapshot> = lock.withLock {
    val key = SnapshotKey(fileSystem.eelDescriptor, baseDir)
    snapshots[key]?.takeIf { System.currentTimeMillis() - it.takenAt < CACHE_TTL_MS }?.let { return PyResult.success(it) }
    val runtime = runtimeOrNull(fileSystem, baseDir)
                  ?: return PyResult.localizedError(PyUvBundle.message("uv.system.python.executable.not.found"))
    val entries = runtime.uvCli().python().list().getOr { return it }
    // Asked only to tell uv's own installs from the ones it merely found. uv's `key` cannot answer that: it carries the
    // full version (`cpython-3.15.0b4-…`) while the directory it installs into carries the short one
    // (`cpython-3.15-…`), so the two do not match for a pre-release.
    // uv gives the path in the form of its own machine, such as `/home/user/...` on WSL: parse it on that machine.
    val uvPythonDir = runtime.uvCli().python().dir().getOrNull()?.trim()?.let { fileSystem.parsePath(it).getOrNull()?.path }
    return PyResult.success(Snapshot(entries, uvPythonDir, System.currentTimeMillis()).also { snapshots[key] = it })
  }

  private val lock = Mutex()
  private val snapshots = mutableMapOf<SnapshotKey, Snapshot>()

  /** One machine and one project directory: uv reads that directory's `.python-version`, so it is part of the answer. */
  private data class SnapshotKey(val descriptor: EelDescriptor?, val baseDir: Path)

  private class Snapshot(val entries: List<UvPythonEntry>, val uvPythonDir: Path?, val takenAt: Long)

  private suspend fun runtimeOrNull(fileSystem: FileSystem<PathHolder.Eel>, baseDir: Path): PyToolRuntime? {
    val uvExecutable = executableOrNull(fileSystem) ?: return null
    return PyToolRuntime(binary = fileSystem.getBinaryToExec(uvExecutable, baseDir), execOptions = ExecOptions())
  }

  private suspend fun executableOrNull(fileSystem: FileSystem<PathHolder.Eel>): PathHolder.Eel? =
    fileSystem.resolveExecutable(UvPyTool.getInstance())
}
