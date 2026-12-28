// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.configurationStore.saveSettings
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsVault
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.python.junit5Tests.framework.env.pyMockInterpreterWithoutModuleFixture
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.getInterpreterIfReady
import com.intellij.python.pyproject.model.evolution.publishInterpreterChanges
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.pyproject.model.evolution.storedInterpreterKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.PY_LIGHT_HOST_KEY
import com.intellij.python.pyproject.model.internal.host.light.PY_LIGHT_INTERPRETERS
import com.intellij.python.pyproject.model.internal.platformBridge.rebuildPyProjectModelForTest
import com.intellij.python.sdk.backend.PIP_MANAGER
import com.intellij.python.sdk.backend.PyInterpreterLibraryName
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.addTestInterpreter
import com.intellij.python.sdk.backend.key
import com.intellij.python.sdk.backend.removeTestInterpreter
import com.intellij.python.sdk.backend.setPyInterpreterDependency
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.PlatformUtils
import com.intellij.util.io.write
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import com.jetbrains.python.sdk.internal.PYTHON_MODULE_ID
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.asPyProjectCandidate
import com.jetbrains.python.project.isMain
import com.jetbrains.python.project.pyProjects
import com.jetbrains.python.sdk.PythonInterpreterListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.minutes

/** The events of [PythonInterpreterListener]. They must be the same for each host of the Python projects. */
internal abstract class PythonInterpreterListenerTest {
  protected data class Event(val pyProject: PyProject, val previous: PythonInterpreter?, val current: PythonInterpreter?)

  private val testDisposable by disposableFixture()
  protected val pathFixture = tempPathFixture()
  protected val projectFixture = projectFixture(pathFixture, openAfterCreation = true)
  protected val firstFixture = projectFixture.pyMockInterpreterWithoutModuleFixture(tempPathFixture(), ownerDir = pathFixture)
  private val secondFixture = projectFixture.pyMockInterpreterWithoutModuleFixture(tempPathFixture(), ownerDir = pathFixture)

  /** Another path, for a project that a test opens itself. */
  private val reopenedPathFixture = tempPathFixture()

  /** Makes the Python project at the base dir of [project], as the host keeps it. */
  protected abstract suspend fun createMainPyProject(project: Project, path: Path): PyProject

  /** Writes [key] where the host stores the interpreter of [pyProject], as an edit of the settings by another writer does. */
  protected abstract suspend fun writeStoredInterpreter(pyProject: PyProject, key: PythonInterpreterKey, name: PyInterpreterLibraryName)

  /** Makes [project] ready for a test. */
  protected open suspend fun prepare(project: Project) {}

  protected open suspend fun save(project: Project) {
    saveSettings(project, forceSavingAllSettings = true)
  }

  @Test
  fun `a set, a replacement and a removal give one event each`(): Unit = timeoutRunBlocking {
    val main = mainPyProject()
    val first = firstFixture.get()
    val second = secondFixture.get()
    val events = recordEvents()

    main.setPythonInterpreter(first).orThrow()
    waitUntilAssertSucceeds { assertThat(events).containsExactly(Event(main, null, first)) }
    main.setPythonInterpreter(second).orThrow()
    waitUntilAssertSucceeds { assertThat(events).containsExactly(Event(main, null, first), Event(main, first, second)) }
    // The same interpreter again is no change, so the next event is the removal.
    main.setPythonInterpreter(second).orThrow()
    main.setPythonInterpreter(null).orThrow()
    waitUntilAssertSucceeds {
      assertThat(events).containsExactly(Event(main, null, first), Event(main, first, second), Event(main, second, null))
    }
    save(main.project)
  }

  @Test
  fun `the model holds the new interpreter inside each callback`(): Unit = timeoutRunBlocking {
    val main = mainPyProject()
    val first = firstFixture.get()
    val key = createEnv(main, "env")
    val seen = CopyOnWriteArrayList<Pair<PythonInterpreter?, PythonInterpreter?>>()
    subscribe { pyProject, _, current -> seen.add(current to pyProject.getInterpreterIfReady()) }
    suspend fun awaitSeen(vararg keys: PythonInterpreterKey?) = waitUntilAssertSucceeds {
      assertThat(seen.map { it.first?.key }).containsExactly(*keys)
      assertThat(seen).allMatch { (current, ofModel) -> current == ofModel }
    }

    main.setPythonInterpreter(first, waitForSnapshot = false).orThrow()
    awaitSeen(first.key)
    // The registry has no record for this key, so the model first holds no interpreter for it.
    writeStored(main, key)
    awaitSeen(first.key, key)
    main.setPythonInterpreter(null, waitForSnapshot = false).orThrow()
    awaitSeen(first.key, key, null)
    save(main.project)
  }

  @Test
  fun `an environment that is there again gives an event from no interpreter`(): Unit = timeoutRunBlocking {
    val main = mainPyProject()
    val first = firstFixture.get()
    setAndAwaitEvent(main, first)
    val registry = PythonInterpreterRegistry.getInstance(main.project)
    val model = EvoPyProjectModel.getInstance(main.project)
    suspend fun awaitSnapshotWith(interpreter: PythonInterpreter?) =
      model.snapshotFlow().first { snapshot -> snapshot.forPyProject(main).let { it != null && it.interpreter == interpreter } }

    val present = awaitSnapshotWith(first)
    registry.removeTestInterpreter(first)
    val gone = awaitSnapshotWith(null)
    registry.addTestInterpreter(first)
    val again = awaitSnapshotWith(first)

    // The flow of the model keeps only the latest snapshot, so its publisher can miss a short absence. This flow gives each one.
    val events = mutableListOf<Event>()
    publishInterpreterChanges(flowOf(present, gone, again)) { pyProject, previous, current -> events += Event(pyProject, previous, current) }
    assertThat(events).containsExactly(Event(main, null, first), Event(main, null, first))
    save(main.project)
  }

  @Test
  fun `a rebuild of the model removes no interpreter`(): Unit = timeoutRunBlocking {
    val main = mainPyProject()
    val project = main.project
    pathFixture.get().resolve("foo").resolve(PY_PROJECT_TOML).write("""
      [project]
      name = "foo"
    """.trimIndent())
    rebuildPyProjectModelForTest(project)
    setAndAwaitEvent(main, firstFixture.get())
    val foo = project.pyProjects.single { it.name == "foo" }
    setAndAwaitEvent(foo, secondFixture.get())
    val events = recordEvents()

    rebuildPyProjectModelForTest(project)
    awaitSnapshot(project)
    PyProjectGraphService.getInstance(project).host.cleanup()
    awaitSnapshot(project)
    rebuildPyProjectModelForTest(project)
    awaitSnapshot(project)

    // The events come in order, so an event of a rebuild would come before this one.
    main.setPythonInterpreter(null).orThrow()
    waitUntilAssertSucceeds {
      assertThat(events.filter { it.current == null }).containsExactly(Event(main, firstFixture.get(), null))
    }
    save(project)
  }

  @Test
  fun `the open of a project removes no interpreter`(): Unit = timeoutRunBlocking(2.minutes) {
    val path = reopenedPathFixture.get()
    val manager = ProjectManagerEx.getInstanceEx()
    val created = checkNotNull(manager.newProjectAsync(path, OPEN_TASK.copy(isNewProject = true)))
    checkNotNull(manager.openProjectAsync(path, OPEN_TASK.copy(isNewProject = true, project = created)))
    val key = try {
      prepare(created)
      val main = createMainPyProject(created, path)
      val key = createEnv(main, "env")
      writeStored(main, key)
      waitUntilAssertSucceeds { assertThat(main.getInterpreterIfReady()?.key).isEqualTo(key) }
      save(created)
      key
    }
    finally {
      manager.forceCloseProjectAsync(created, save = true)
    }

    val events = recordEvents()
    val reopened = checkNotNull(manager.openProjectAsync(path, OPEN_TASK))
    try {
      prepare(reopened)
      val model = EvoPyProjectModel.getInstance(reopened)
      val main = model.snapshotFlow().first { it.main?.interpreter != null }.main!!.pyProject
      assertThat(main.storedInterpreterKey()).isEqualTo(key)

      // The events come in order, so an event of the open would come before this one.
      main.setPythonInterpreter(null).orThrow()
      waitUntilAssertSucceeds {
        assertThat(events.filter { it.current == null }.map { it.pyProject to it.previous?.key }).containsExactly(main to key)
      }
      save(reopened)
    }
    finally {
      manager.forceCloseProjectAsync(reopened, save = false)
    }
  }

  private suspend fun mainPyProject(): PyProject {
    prepare(projectFixture.get())
    return createMainPyProject(projectFixture.get(), pathFixture.get())
  }

  protected fun recordEvents(): List<Event> {
    val events = CopyOnWriteArrayList<Event>()
    subscribe { pyProject, previous, current -> events.add(Event(pyProject, previous, current)) }
    return events
  }

  private fun subscribe(onChange: (PyProject, PythonInterpreter?, PythonInterpreter?) -> Unit) {
    ApplicationManager.getApplication().messageBus.connect(testDisposable).subscribe(PythonInterpreterListener.TOPIC, object : PythonInterpreterListener {
      override fun interpreterChanged(pyProject: PyProject, previous: PythonInterpreter?, current: PythonInterpreter?) {
        onChange(pyProject, previous, current)
      }
    })
  }

  /**
   * Sets [interpreter], and waits for its event, so that a later recorder does not get it. In the light host a nested
   * project without an interpreter of its own takes the one of its parent, so it can have an event too.
   */
  private suspend fun setAndAwaitEvent(pyProject: PyProject, interpreter: PythonInterpreter) {
    val events = recordEvents()
    pyProject.setPythonInterpreter(interpreter).orThrow()
    waitUntilAssertSucceeds { assertThat(events).anyMatch { it.pyProject == pyProject && it.current == interpreter } }
  }

  /** Waits until the model holds each change up to now. */
  private suspend fun awaitSnapshot(project: Project) {
    checkNotNull(EvoPyProjectModel.getInstance(project).awaitInterpreterOf(project.pyProjects))
  }

  private suspend fun writeStored(pyProject: PyProject, key: PythonInterpreterKey) {
    writeStoredInterpreter(pyProject, key, PyInterpreterLibraryName.of(pyProject.baseDir, key))
  }

  /** An environment at [home] in [pyProject] that the registry can build an interpreter from, and that has no record. */
  private suspend fun createEnv(pyProject: PyProject, home: String): PythonInterpreterKey {
    // Both layouts, because `VirtualEnvReader` reads `Scripts/python.exe` on Windows and `bin/python` on posix.
    withContext(Dispatchers.IO) {
      for (binary in listOf(Path.of("bin", "python"), Path.of("Scripts", "python.exe")).map(pyProject.baseDir.resolve(home)::resolve)) {
        binary.parent.createDirectories()
        binary.createFile()
        checkNotNull(VfsUtil.findFile(binary, true))
      }
    }
    return PythonInterpreterKey(pyProject.baseDir, PyInterpreterRef(PyInterpreterRef.Mode.Native, PIP_MANAGER, PyEnvRef(home)))
  }

  private companion object {
    val OPEN_TASK = OpenProjectTask {
      isNewProject = false
      runConfigurators = false
      showWelcomeScreen = false
      useDefaultProjectAsTemplate = false
    }
  }
}

@TestApplication
@RegistryKeyAppLevel(key = PY_LIGHT_HOST_KEY, value = "false")
@Subsystems.Interpreters
@Layers.Functional
internal class ModuleHostPythonInterpreterListenerTest : PythonInterpreterListenerTest() {
  @Test
  fun `a module that is a Python project only by its interpreter gives each event`(): Unit = timeoutRunBlocking {
    val candidate = createPyProject(projectFixture.get(), pathFixture.get(), moduleType = "")
    // In PyCharm each module with a content root is a Python project, also without an interpreter.
    assertThat(projectFixture.get().pyProjects.isEmpty()).isEqualTo(!PlatformUtils.isPyCharm())
    val first = firstFixture.get()
    val events = recordEvents()
    val expected = mutableListOf<Event>()

    for ((previous, current) in listOf(null to first, first to null, null to first)) {
      candidate.setPythonInterpreter(current).orThrow()
      expected += Event(candidate, previous, current)
      waitUntilAssertSucceeds { assertThat(events).containsExactlyElementsOf(expected) }
    }
    save(projectFixture.get())
  }

  override suspend fun createMainPyProject(project: Project, path: Path): PyProject = createPyProject(project, path, PYTHON_MODULE_ID)

  private suspend fun createPyProject(project: Project, path: Path, moduleType: String): PyProject {
    val module = edtWriteAction { ModuleManager.getInstance(project).newModule(path.resolve("main.iml"), moduleType) }
    val root = withContext(Dispatchers.IO) { checkNotNull(VfsUtil.findFile(path, true)) }
    ModuleRootModificationUtil.updateModel(module) { it.addContentEntry(root) }
    return checkNotNull(module.asPyProjectCandidate())
  }

  override suspend fun writeStoredInterpreter(pyProject: PyProject, key: PythonInterpreterKey, name: PyInterpreterLibraryName) {
    pyProject.project.workspaceModel.update("Write the interpreter library entry as a reload of the .iml does") { storage ->
      val entity = checkNotNull(pyProject.platformModule!!.findModuleEntity(storage))
      storage.modifyModuleEntity(entity) { dependencies.setPyInterpreterDependency(name) }
    }
  }
}

/** The project has no module of the platform at all, as a light session has. */
@TestApplication
@RegistryKeyAppLevel(key = PY_LIGHT_HOST_KEY, value = "true")
@Subsystems.Interpreters
@Layers.Functional
internal class LightHostPythonInterpreterListenerTest : PythonInterpreterListenerTest() {
  /** A unit test runs no project activity, so nothing starts the first reload of the project settings. */
  override suspend fun prepare(project: Project) {
    SettingsVault.getInstance().reload(SettingsContext.project(project))
  }

  override suspend fun createMainPyProject(project: Project, path: Path): PyProject {
    assertThat(ModuleManager.getInstance(project).modules).isEmpty()
    return project.pyProjects.single { it.isMain }.also { assertThat(it.platformModule).isNull() }
  }

  override suspend fun writeStoredInterpreter(pyProject: PyProject, key: PythonInterpreterKey, name: PyInterpreterLibraryName) {
    PY_LIGHT_INTERPRETERS[SettingsContext.project(pyProject.project)] = mapOf("." to name.toString())
  }

  override suspend fun save(project: Project) {
    super.save(project)
    SettingsVault.getInstance().flush(SettingsContext.project(project))
  }
}
