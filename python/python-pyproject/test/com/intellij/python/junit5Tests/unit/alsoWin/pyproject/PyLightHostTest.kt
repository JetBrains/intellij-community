// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsVault
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.api.InterpreterConfigurationResult
import com.intellij.python.pyproject.model.api.SdkForModuleConfigInstruction
import com.intellij.python.pyproject.model.api.autoConfigureSdkExistingOnly
import com.intellij.python.pyproject.model.api.isPyProjectTomlBased
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.StoredInterpreterReference
import com.intellij.python.pyproject.model.evolution.findRunConfigurationPyProject
import com.intellij.python.pyproject.model.evolution.keyOf
import com.intellij.python.pyproject.model.evolution.storedInterpreterKey
import com.intellij.python.pyproject.model.internal.SuggestedSdk
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.PY_LIGHT_HOST_KEY
import com.intellij.python.pyproject.model.internal.host.light.LightHost
import com.intellij.python.pyproject.model.internal.host.light.PY_LIGHT_INTERPRETERS
import com.intellij.python.pyproject.model.internal.host.light.PY_LIGHT_SETTINGS
import com.intellij.python.pyproject.model.internal.platformBridge.rebuildPyProjectModelForTest
import com.intellij.python.pyproject.model.internal.suggestSdk
import com.intellij.python.pytools.common.FusId
import com.intellij.python.sdk.backend.PyInterpreterLibraryName
import com.intellij.python.sdk.backend.PyInterpreterOwnerDir
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.io.write
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.Result
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.project.asPyProjectOrCandidate
import com.jetbrains.python.project.containsFile
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectSettingsKey
import com.jetbrains.python.project.findPyProjectForFile
import com.jetbrains.python.project.isMain
import com.jetbrains.python.project.pyProjects
import com.jetbrains.python.project.sourceRoots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.assertj.core.api.InstanceOfAssertFactories.type
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Tests that the light host keeps the Python projects without modules, and serves the `PyProject` API. */
@TestApplication
@RegistryKeyAppLevel(key = PY_LIGHT_HOST_KEY, value = "true")
@Subsystems.IDE
@Layers.Functional
internal class PyLightHostTest {
  private val pathFixture = tempPathFixture()

  private val projectFixture = projectFixture(pathFixture, openAfterCreation = true)

  // A PyCharm project has its root module with a content root at the base dir. The light host writes no module besides it.
  private val rootModuleFixture = projectFixture.moduleFixture(pathFixture, addPathToSourceRoot = true)

  // A directory under no content root of the project.
  private val outsidePathFixture = tempPathFixture()

  @BeforeEach
  fun writeTomls(): Unit = timeoutRunBlocking {
    for (member in listOf("foo", "bar", "foo/nested")) {
      val dir = pathFixture.get().resolve(member)
      dir.resolve(PY_PROJECT_TOML).write("""
        [project]
        name = "${member.substringAfterLast('/')}"
      """.trimIndent())
      dir.resolve("main.py").write("")
    }
    // A unit test runs no project activity, so nothing starts the first reload of the project settings. The host reads
    // the stored interpreters only when the settings are ready.
    SettingsVault.getInstance().reload(SettingsContext.project(projectFixture.get()))
  }

  @Test
  fun `manual roots reach the model and survive discovery without replacing automatic roots`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val base = pathFixture.get()
    val manual = base.resolve("foo/nested/lib")
    val auto = base.resolve("foo/nested/src")
    manual.resolve("main.py").write("")
    auto.resolve("main.py").write("")
    rebuildPyProjectModelForTest(project)
    val host = PyProjectGraphService.getInstance(project).host as LightHost
    val model = EvoPyProjectModel.getInstance(project)
    val nested = project.pyProjects.single { it.name == "nested" }
    val parent = project.pyProjects.single { it.name == "foo" }
    val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(manual)!!

    suspend fun awaitRoot(marked: Boolean) {
      model.snapshotFlow().first { snapshot ->
        val node = snapshot.source.graph.projects.single { it.baseDir == nested.baseDir }
        (manual in node.sourceRoots) == marked && auto in node.sourceRoots
      }
      readAction {
        assertThat(root in nested.sourceRoots()).isEqualTo(marked)
        assertThat(parent.sourceRoots()).doesNotContain(root)
      }
    }

    suspend fun toggle() {
      val action = requireNotNull(ActionManager.getInstance().getAction("Python.LightSourceRoot"))
      val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
        .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(root)).build()
      val event = TestActionEvent.createTestEvent(action, context)
      readAction { action.update(event) }
      assertThat(event.presentation.isEnabledAndVisible).isTrue()
      withContext(Dispatchers.EDT) { action.actionPerformed(event) }
    }

    awaitRoot(false)
    assertThat(host.sourceRootMark(auto)).isNull()
    assertThat(host.sourceRootMark(outsidePathFixture.get())).isNull()
    assertThat(host.sourceRootMark(manual)).isFalse()
    toggle()
    awaitRoot(true)
    val version = host.currentSnapshot.version
    host.setSourceRoot(manual, true)
    assertThat(host.currentSnapshot.version).isEqualTo(version)
    rebuildPyProjectModelForTest(project)
    assertThat(host.sourceRootMark(manual)).isTrue()
    toggle()
    awaitRoot(false)
    SettingsVault.getInstance().flush(SettingsContext.project(project))
  }

  @Test
  fun `a rebuild gives the projects and the main project, and no module`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val modulesBefore = ModuleManager.getInstance(project).modules.toSet()

    rebuildPyProjectModelForTest(project)

    assertThat(PyProjectGraphService.getInstance(project).host).isInstanceOf(LightHost::class.java)
    assertThat(project.pyProjects.map { it.name }).containsExactlyInAnyOrder(project.name, "foo", "bar", "nested")
    assertThat(project.pyProjects.map { it.platformModule }).describedAs("a light project has no module").containsOnlyNulls()
    assertThat(project.pyProjects).allMatch { it.isValid }
    assertThat(ModuleManager.getInstance(project).modules.toSet()).describedAs("the light host writes no module").isEqualTo(modulesBefore)
  }

  @Test
  fun `a run configuration follows parent segments in the working directory`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = pathFixture.get().resolve("foo")

    fun owner(path: String) = findRunConfigurationPyProject(project, foo.resolve(path).toString())?.baseDir

    assertThat(owner("nested/../missing")).isEqualTo(foo)
    assertThat(owner("./nested/missing")).isEqualTo(foo.resolve("nested"))
    assertThat(owner("nested/../../..")).isEqualTo(pathFixture.get())
  }

  @Test
  fun `the roots and the file lookup come from the light host`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = project.pyProjects.single { it.name == "foo" }
    val fooDir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(foo.baseDir)!!
    val fooFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(foo.baseDir.resolve("main.py"))!!

    readAction {
      assertThat(foo.contentRoots).containsExactly(fooDir)
      assertThat(project.findPyProjectForFile(fooFile)).isEqualTo(foo)
      assertThat(foo.containsFile(fooFile)).isTrue()
      assertThat(project.pyProjects.single { it.name == "bar" }.containsFile(fooFile)).isFalse()
    }
  }

  @Test
  fun `a file is in the deepest project that holds it, and a file outside each project is in none`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = project.pyProjects.single { it.name == "foo" }
    val nested = project.pyProjects.single { it.name == "nested" }
    val nestedFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(nested.baseDir.resolve("main.py"))!!
    val outsideFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(outsidePathFixture.get().resolve("main.py").apply { write("") })!!

    readAction {
      assertThat(project.findPyProjectForFile(nestedFile)).isEqualTo(nested)
      assertThat(foo.containsFile(nestedFile)).describedAs("the nested project holds the file").isFalse()
      assertThat(project.findPyProjectForFile(outsideFile)).isNull()
    }
  }

  @Test
  fun `the interpreter of a project is stored in the setting of its directory, and a read sees it at once`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = project.pyProjects.single { it.name == "foo" }
    val host = PyProjectGraphService.getInstance(project).host as LightHost

    host.writeInterpreterName(foo, INTERPRETER_NAME).orThrow()
    // The save of the settings file is debounced. The test directory goes away after the test, so save it now.
    SettingsVault.getInstance().flush(SettingsContext.project(project))

    assertThat(foo.storedInterpreterKey()).describedAs("the current read holds the write before a pass").isEqualTo(project.keyOf(INTERPRETER_NAME))
    val read = PyProjectGraphService.getInstance(project).awaitCurrentGraph()
    assertThat(read?.nodeOf(foo)?.interpreter)
      .asInstanceOf(type(StoredInterpreterReference.Library::class.java))
      .extracting { it.key }
      .isEqualTo(project.keyOf(INTERPRETER_NAME))

    host.writeInterpreterName(foo, null).orThrow()
    SettingsVault.getInstance().flush(SettingsContext.project(project))
    assertThat(foo.storedInterpreterKey()).describedAs("a write of no interpreter removes it").isNull()
  }

  @Test
  fun `a project without an interpreter of its own has the one of the parent directory`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val projects = project.pyProjects.associateBy { it.name }
    val host = PyProjectGraphService.getInstance(project).host as LightHost

    host.writeInterpreterName(projects.getValue("foo"), INTERPRETER_NAME).orThrow()
    SettingsVault.getInstance().flush(SettingsContext.project(project))

    assertThat(PY_LIGHT_INTERPRETERS[SettingsContext.project(project)])
      .describedAs("the project holds the value, because light mode has no layer for a directory")
      .containsExactly(entry("foo", INTERPRETER_NAME.toString()))
    assertThat(projects.getValue("nested").storedInterpreterKey()).isEqualTo(project.keyOf(INTERPRETER_NAME))
    assertThat(projects.getValue("bar").storedInterpreterKey()).isNull()
  }

  @OptIn(PyInternalExecApi::class)
  @Test
  fun `an interpreter that the settings cannot take gives a failure`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val host = PyProjectGraphService.getInstance(project).host as LightHost
    val gone = PyProject(pathFixture.get().resolve("gone"), project, "gone", null)
    val outside = PyProject(outsidePathFixture.get(), project, "outside", null)

    assertThat(host.writeInterpreterName(gone, INTERPRETER_NAME))
      .describedAs("the directory does not exist")
      .isInstanceOf(Result.Failure::class.java)
    assertThat(host.writeInterpreterName(outside, INTERPRETER_NAME))
      .describedAs("the directory is outside the project")
      .isInstanceOf(Result.Failure::class.java)
  }

  @Test
  fun `the module of the platform maps to the main project, and only a project with a toml has a suggestion`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val main = project.pyProjects.single { it.name == project.name }
    val foo = project.pyProjects.single { it.name == "foo" }

    assertThat(rootModuleFixture.get().asPyProjectOrCandidate()).isEqualTo(main)
    val snapshot = EvoPyProjectModel.getInstance(project).snapshot()
    assertThat(snapshot.forModule(rootModuleFixture.get())?.pyProject).describedAs("a run configuration holds the module of the platform").isEqualTo(main)
    assertThat(snapshot.forPyProject(foo)?.pyProject).isEqualTo(foo)
    assertThat(main.isPyProjectTomlBased).isFalse()
    assertThat(foo.isPyProjectTomlBased).isTrue()
    assertThat(main.suggestSdk()).isNull()
    assertThat(foo.suggestSdk())
      .asInstanceOf(type(SuggestedSdk.PyProjectIndependent::class.java))
      .extracting { it.moduleDir }
      .isEqualTo(foo.baseDir)
  }

  @Test
  fun `a project reads its own settings at once, and they are stored in the setting of its directory`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = project.pyProjects.single { it.name == "foo" }
    val bar = project.pyProjects.single { it.name == "bar" }

    TEST_SETTINGS.storeOf(foo).update { it.value = "written" }
    OTHER_SETTINGS.storeOf(foo).update { it.value = "other" }

    assertThat(TEST_SETTINGS.storeOf(foo).read().value).describedAs("a read holds the write at once").isEqualTo("written")
    assertThat(OTHER_SETTINGS.storeOf(foo).read().value).describedAs("each key keeps its own state").isEqualTo("other")
    assertThat(TEST_SETTINGS.storeOf(bar).read().value).describedAs("another project reads the default state").isEqualTo("default")
    // The vault applies a write later, and it saves the file with a delay. The flush waits for both.
    SettingsVault.getInstance().flush(SettingsContext.project(project))
    assertThat(readAction { PY_LIGHT_SETTINGS[SettingsContext.project(project)]?.get("foo") })
      .containsEntry("PyLightHostTest.value", "written")
      .containsEntry("PyLightHostOtherTest.value", "other")
    assertThat(TEST_SETTINGS.storeOf(foo).read().value).describedAs("a read holds the stored write").isEqualTo("written")
  }

  @Test
  fun `the setting of a directory holds only the options that differ from the default state`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = project.pyProjects.single { it.name == "foo" }

    OTHER_SETTINGS.applyTemplate(foo)
    SettingsVault.getInstance().flush(SettingsContext.project(project))
    assertThat(readAction { PY_LIGHT_SETTINGS[SettingsContext.project(project)]?.get("foo") })
      .describedAs("settings for new projects in the default state leave no value")
      .isNull()

    TEST_SETTINGS.storeOf(foo).update { it.flag = true }
    OTHER_SETTINGS.storeOf(foo).write(TestSettings())

    SettingsVault.getInstance().flush(SettingsContext.project(project))
    assertThat(readAction { PY_LIGHT_SETTINGS[SettingsContext.project(project)]?.get("foo") })
      .describedAs("a changed option is stored, and an option with its default value or a key in its default state is not")
      .containsExactly(entry("PyLightHostTest.flag", "true"))
    assertThat(TEST_SETTINGS.storeOf(foo).read())
      .extracting(TestSettings::value, TestSettings::flag)
      .containsExactly("default", true)

    TEST_SETTINGS.storeOf(foo).update { it.flag = false }
    SettingsVault.getInstance().flush(SettingsContext.project(project))
    assertThat(readAction { PY_LIGHT_SETTINGS[SettingsContext.project(project)]?.get("foo") })
      .describedAs("a project back in its default state has no value")
      .isNull()
    assertThat(TEST_SETTINGS.hasStoredState(foo)).isFalse()
  }

  @Test
  fun `a child can reset the last option that it inherits from its parent`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val parent = project.pyProjects.single { it.name == "foo" }
    val child = project.pyProjects.single { it.name == "nested" }
    TEST_SETTINGS.storeOf(parent).update { it.flag = true }
    assertThat(TEST_SETTINGS.storeOf(child).read().flag).isTrue()

    TEST_SETTINGS.storeOf(child).write(TestSettings())
    assertThat(TEST_SETTINGS.storeOf(child).read().flag).isFalse()
    val context = SettingsContext.project(project)
    SettingsVault.getInstance().flush(context)
    SettingsVault.getInstance().reload(context)
    assertThat(PY_LIGHT_SETTINGS[context]).containsEntry("foo/nested", emptyMap())
    assertThat(TEST_SETTINGS.storeOf(child).read().flag).isFalse()
    assertThat(TEST_SETTINGS.storeOf(parent).read().flag).isTrue()
  }

  @Test
  fun `the settings for new projects do not replace the stored settings of a project`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = project.pyProjects.single { it.name == "foo" }
    val bar = project.pyProjects.single { it.name == "bar" }
    TEST_SETTINGS.storeOf(foo).update { it.value = "written" }

    TEST_SETTINGS.applyTemplate(foo)
    TEST_SETTINGS.applyTemplate(bar)

    assertThat(TEST_SETTINGS.storeOf(foo).read().value).describedAs("a project that stores a state keeps it").isEqualTo("written")
    assertThat(TEST_SETTINGS.storeOf(bar).read().value).describedAs("a project without a state gets the template").isEqualTo("template")
    SettingsVault.getInstance().flush(SettingsContext.project(project))
  }

  @Test
  fun `the automatic interpreter setup of a project without a module gives a result and no failure`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val main = project.pyProjects.single { it.isMain }
    val foo = project.pyProjects.single { it.name == "foo" }

    val result = SdkForModuleConfigInstruction.SameAs(foo, main, FusId("uv")).autoConfigureSdkExistingOnly()

    assertThat(result).describedAs("the main project has no interpreter to inherit")
      .isInstanceOf(InterpreterConfigurationResult.ParentHasNoInterpreter::class.java)
  }

  @Test
  fun `a project with the name of the main project gets the next free name`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    pathFixture.get().resolve("twin").resolve(PY_PROJECT_TOML).write("""
      [project]
      name = "${project.name}"
    """.trimIndent())

    rebuildPyProjectModelForTest(project)

    assertThat(project.pyProjects.map { it.name }).containsExactlyInAnyOrder(project.name, "${project.name}@1", "foo", "bar", "nested")
    assertThat(project.pyProjects.single { it.name == project.name }.baseDir).isEqualTo(pathFixture.get())
  }

  @Test
  fun `a cleanup leaves the main project, and the other projects are not valid`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    rebuildPyProjectModelForTest(project)
    val foo = project.pyProjects.single { it.name == "foo" }

    PyProjectGraphService.getInstance(project).host.cleanup()

    assertThat(foo.isValid).isFalse()
    assertThat(project.pyProjects.map { it.name }).containsExactly(project.name)
  }
}

/** The state of [TEST_SETTINGS] and of [OTHER_SETTINGS]. */
internal class TestSettings {
  var value: String = "default"
  var flag: Boolean = false
}

private val TEST_SETTINGS = PyProjectSettingsKey("PyLightHostTest", TestSettings::class.java, ::TestSettings) {
  TestSettings().apply { value = "template" }
}

private val OTHER_SETTINGS = PyProjectSettingsKey("PyLightHostOtherTest", TestSettings::class.java, ::TestSettings, ::TestSettings)

private val INTERPRETER_NAME = PyInterpreterLibraryName(PyInterpreterOwnerDir.parse("foo")!!, PyInterpreterRef.native(FusId("uv"), PyEnvRef(".venv")))
