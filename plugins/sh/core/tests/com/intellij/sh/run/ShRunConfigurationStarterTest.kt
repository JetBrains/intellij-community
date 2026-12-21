// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/air-chat-code-block-run-configuration.spec.md
// @spec plugins/sh/spec/markdown-code-block-run-configuration.spec.md
// @spec plugins/sh/spec/shell-file-run-configuration-association.spec.md
// @spec plugins/sh/spec/shebang-file-run-configuration-association.spec.md
// @spec plugins/sh/spec/shared-run-configuration.spec.md
// @spec plugins/sh/spec/windows-batch-file-run-configuration.spec.md

import com.intellij.CommonBundle
import com.intellij.execution.BeforeRunTask
import com.intellij.execution.PsiLocation
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.SingleConfigurationConfigurable
import com.intellij.execution.runners.ExecutionUtil
import com.intellij.execution.ui.FrameRunConfigurations
import com.intellij.ide.TrustedFiles
import com.intellij.ide.TrustedFilesService
import com.intellij.lang.Language
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.mock.MockVirtualFile
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.options.ex.SingleConfigurableEditor
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.setEelDescriptor
import com.intellij.platform.project.projectId
import com.intellij.psi.MultiplePsiFilesPerDocumentFileViewProvider
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.psi.impl.source.PsiPlainTextFileImpl
import com.intellij.sh.ShBundle
import com.intellij.sh.ShFileType
import com.intellij.sh.ShLanguage
import com.intellij.sh.parser.ShShebangParserUtil
import com.intellij.sh.psi.ShFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Path
import java.awt.event.ActionEvent
import java.util.concurrent.atomic.AtomicReference
import javax.swing.Action

private const val PARALLEL_RUNS = 20

private val TEST_BEFORE_RUN_TASK = Key.create<TestBeforeRunTask>("ShRunConfigurationStarterTest.BeforeRunTask")

private class TestBeforeRunTask : BeforeRunTask<TestBeforeRunTask>(TEST_BEFORE_RUN_TASK)

private fun enabledBeforeRunTask(): BeforeRunTask<*> = TestBeforeRunTask().apply { isEnabled = true }

@TestApplication
internal class ShRunConfigurationStarterTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
    private val scriptFixture = sourceRootFixture.psiFileFixture("starter.sh", "echo test")
    private val scriptBodyFixture = sourceRootFixture.psiFileFixture("script-body.sh", "echo before\n")
    private val eligibleScriptFixture = sourceRootFixture.psiFileFixture("eligible.sh", "#!/bin/bash\necho test\n")
    private val deletedScriptFixture = sourceRootFixture.psiFileFixture("deleted.sh", "echo test")
    private val textFixture = sourceRootFixture.psiFileFixture("starter.txt", "echo test")
    private val batchFixture = sourceRootFixture.psiFileFixture("starter.bat", "@echo off\r\necho test\r\n")
    private val shebangFixture = sourceRootFixture.psiFileFixture("hello.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val longShebangFixture = sourceRootFixture.psiFileFixture("tool.py", "#!/usr/bin/env -S uv run --script\nprint(1)\n")
    private val envShellFixture = sourceRootFixture.psiFileFixture("env.sh", "#!/usr/bin/env bash\necho 1\n")
    private val longShellShebangFixture = sourceRootFixture.psiFileFixture("tool.sh", "#!/usr/bin/env -S uv run --script\necho 1\n")
    private val temporaryShebangFixture = sourceRootFixture.psiFileFixture("temporary.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val savedShebangFixture = sourceRootFixture.psiFileFixture("saved.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val matchingShebangFixture = sourceRootFixture.psiFileFixture("matching.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val removedShebangFixture = sourceRootFixture.psiFileFixture("removed.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val temporaryShellFixture = sourceRootFixture.psiFileFixture("temporary.sh", "#!/bin/bash\necho 1\n")
    private val contextShellFixture = sourceRootFixture.psiFileFixture("context.sh", "#!/bin/bash\necho 1\n")
    private val contextMenuShellFixture = sourceRootFixture.psiFileFixture("context-menu.sh", "#!/bin/bash -e\necho 1\n")
    private val savedShellFixture = sourceRootFixture.psiFileFixture("saved.sh", "#!/bin/bash\necho 1\n")
    private val noShebangShellFixture = sourceRootFixture.psiFileFixture("removed.sh", "#!/bin/bash -e\necho 1\n")
    private val editedShellFixture = sourceRootFixture.psiFileFixture("edited.sh", "#!/bin/zsh\necho 1\n")
    private val canceledEditFixture = sourceRootFixture.psiFileFixture("cancel-edit.sh", "#!/bin/bash\necho 1\n")
    private val projectDirectoryMarkdownFixture = sourceRootFixture.psiFileFixture("project-directory.md", "```bash\npwd\n```\n")
    private val fileDirectoryMarkdownFixture = sourceRootFixture.psiFileFixture("file-directory.md", "```bash\npwd\n```\n")
    private val editedMarkdownFixture = sourceRootFixture.psiFileFixture("edited.md", "```bash\npwd\n```\n")
  }

  private val project get() = projectFixture.get()

  private val starter get() = project.service<ShRunConfigurationStarter>() as ShRunConfigurationStarterImpl

  private val defaultShell = FakeDefaultShellPathProvider()

  private val shellDirectory by tempPathFixture()

  private val disposable: Disposable = Disposer.newDisposable()

  @BeforeEach
  fun setUp() {
    project.registerOrReplaceServiceInstance(ShDefaultShellPathProvider::class.java, defaultShell, disposable)
  }

  /** Removes each Shell Script configuration, so a failed test leaves none in the shared project. */
  @AfterEach
  fun tearDown() {
    Disposer.dispose(disposable)
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        val runManager = RunManager.getInstance(project)
        for (settings in runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())) {
          runManager.removeConfiguration(settings)
        }
      }
    }
    assertThat(defaultShell.callsUnderReadLock.get()).describedAs("calls of the default shell under a read lock").isZero()
  }

  @Test
  fun `a standalone trusted shell file on disk gets a configuration`(): Unit = timeoutRunBlocking {
    val file = eligibleScriptFixture.get()
    val virtualFile = readAction {
      assertThat(file).isInstanceOf(ShFile::class.java)
      assertThat(file.isValid).isTrue()
      val virtualFile = file.virtualFile!!
      assertThat(virtualFile.isInLocalFileSystem).isTrue()
      assertThat(virtualFile.parent).isNotNull()
      assertThat(TrustedFiles.isTrusted(virtualFile, project)).isTrue()
      assertThat(starter.canConfigure(file)).isTrue()
      virtualFile
    }

    val configuration = starter.prepare(file)!!.configuration as ShRunConfiguration

    assertThat(configuration.isExecuteScriptFile).isTrue()
    assertThat(configuration.scriptPath).isEqualTo(virtualFile.path)
    assertThat(configuration.scriptWorkingDirectory).isEqualTo(virtualFile.parent.path)
    assertThat(configuration.interpreterPath).isEqualTo("/bin/bash")
  }

  @Test
  fun `a shell root in a file with multiple languages gets no configuration`(): Unit = timeoutRunBlocking {
    val standalone = eligibleScriptFixture.get()
    val shellRoot = readAction {
      assertThat(starter.canConfigure(standalone)).isTrue()
      val virtualFile = standalone.virtualFile!!
      val provider = PlainTextAndShellViewProvider(PsiManager.getInstance(project), virtualFile, true)
      val file = provider.getPsi(ShLanguage.INSTANCE) as ShFile
      assertThat(provider.allFiles).hasSize(2)
      assertThat(file.isValid).isTrue()
      assertThat(file.virtualFile).isSameAs(virtualFile)
      file
    }

    assertIneligible(shellRoot)
  }

  @Test
  fun `a deleted shell file gets no configuration`(): Unit = timeoutRunBlocking {
    val file = deletedScriptFixture.get()
    val virtualFile = readAction {
      assertThat(starter.canConfigure(file)).isTrue()
      file.virtualFile!!
    }
    edtWriteAction { virtualFile.delete(this) }
    assertThat(readAction { file.isValid }).isFalse()

    assertIneligible(file)
  }

  @Test
  fun `an untrusted shell file gets no configuration`(): Unit = timeoutRunBlocking {
    val file = eligibleScriptFixture.get()
    val virtualFile = readAction {
      assertThat(starter.canConfigure(file)).isTrue()
      file.virtualFile!!
    }
    val application = ApplicationManager.getApplication()
    val trustService = application.service<TrustedFilesService>()
    application.registerOrReplaceServiceInstance(TrustedFilesService::class.java, object : TrustedFilesService by trustService {
      override fun isTrusted(file: VirtualFile, project: Project): Boolean =
        file != virtualFile && trustService.isTrusted(file, project)
    }, disposable)
    assertThat(readAction { TrustedFiles.isTrusted(virtualFile, project) }).isFalse()

    assertIneligible(file)
  }

  @Test
  fun `a shell file without a parent directory gets no configuration`(): Unit = timeoutRunBlocking {
    val virtualFile = MockVirtualFile("parentless.sh", "echo test")
    val file = readAction {
      val file = ShFile(SingleRootFileViewProvider(PsiManager.getInstance(project), virtualFile, true, ShFileType.INSTANCE))
      assertThat(file.isValid).isTrue()
      assertThat(file.virtualFile).isSameAs(virtualFile)
      assertThat(virtualFile.parent).isNull()
      file
    }

    assertIneligible(file)
  }

  @Test
  fun `a file of another language without a parent directory gets no configuration`(): Unit = timeoutRunBlocking {
    val virtualFile = MockVirtualFile("parentless.txt", "#!/usr/bin/env python3\nprint(1)\n")
    val file = readAction {
      val file = PsiPlainTextFileImpl(SingleRootFileViewProvider(PsiManager.getInstance(project), virtualFile, true, PlainTextFileType.INSTANCE))
      assertThat(file.isValid).isTrue()
      assertThat(file.virtualFile).isSameAs(virtualFile)
      assertThat(virtualFile.parent).isNull()
      assertThat(ShShebangParserUtil.readShebang(file)).isEqualTo("/usr/bin/env python3")
      file
    }

    assertIneligible(file)
  }

  @Test
  fun `an in-memory shell file gets no configuration`(): Unit = timeoutRunBlocking {
    val script = eligibleScriptFixture.get()
    val file = readAction {
      val directory = script.virtualFile!!.parent
      val virtualFile = object : LightVirtualFile("memory.sh", ShFileType.INSTANCE, "echo test") {
        override fun getParent(): VirtualFile = directory
      }
      val file = ShFile(SingleRootFileViewProvider(PsiManager.getInstance(project), virtualFile, true, ShFileType.INSTANCE))
      assertThat(file.isValid).isTrue()
      assertThat(file.virtualFile).isSameAs(virtualFile)
      assertThat(virtualFile.parent).isNotNull()
      file
    }

    assertIneligible(file)
  }

  @Test
  fun `a shell file without a shebang gets the default shell`(): Unit = timeoutRunBlocking {
    val file = scriptFixture.get()
    assertThat(readAction { starter.canConfigure(file) }).isTrue()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
      assertThat(configuration.interpreterOptions).isEmpty()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a shell file without a shebang gets a new configuration after a change of the default shell`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val settings = starter.prepare(script)!!
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).makeStable(settings)
    }
    assertThat(starter.prepare(script)).isSameAs(settings)

    defaultShell.shell = fakeShellPath("other-default-shell")
    val replacement = starter.prepare(script)!!

    assertThat(replacement).isNotSameAs(settings)
    assertThat((replacement.configuration as ShRunConfiguration).interpreterPath).isEqualTo(fakeShellPath("other-default-shell"))
    assertThat((settings.configuration as ShRunConfiguration).interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
  }

  @Test
  fun `a saved configuration with a last slash in its paths is found`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val script = scriptFixture.get()
    val settings = starter.prepare(script)!!
    try {
      withContext(Dispatchers.EDT) {
        runManager.makeStable(settings)
      }
      val configuration = settings.configuration as ShRunConfiguration
      configuration.scriptWorkingDirectory = script.virtualFile.parent.path + "/"

      assertThat(starter.prepare(script)).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `changes to run settings preserve the association with the shell file`(): Unit = timeoutRunBlocking {
    val file = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    val configuration = settings.configuration as ShRunConfiguration
    val editedSettings = AtomicReference<RunnerAndConfigurationSettings>()
    starter.setEditorDialog(disposable) { settings, _ ->
      editedSettings.set(settings)
      false
    }
    val changes = mapOf<String, () -> Unit>(
      "name" to { settings.name = "Build project" },
      "environment" to { configuration.envData = EnvironmentVariablesData.create(mapOf("MODE" to "custom"), false) },
      "before-run tasks" to { configuration.beforeRunTasks = listOf(enabledBeforeRunTask()) },
      "output destination" to { configuration.isExecuteInTerminal = !configuration.isExecuteInTerminal },
    )

    for ((field, change) in changes) {
      withContext(Dispatchers.EDT) { change() }

      assertThat(starter.prepare(file)).describedAs(field).isSameAs(settings)
      assertThat(starter.edit(file)).describedAs(field).isTrue()
      assertThat(editedSettings.getAndSet(null)).describedAs(field).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
  }

  @Test
  fun `a change of the interpreter or its options makes Run and Modify create a configuration`(): Unit = timeoutRunBlocking {
    val file = editedShellFixture.get()
    val runManager = RunManager.getInstance(project)
    val editedSettings = AtomicReference<RunnerAndConfigurationSettings>()
    starter.setEditorDialog(disposable) { settings, _ ->
      editedSettings.set(settings)
      false
    }
    val changes = mapOf<String, (ShRunConfiguration) -> Unit>(
      "interpreter" to { it.interpreterPath = "/bin/bash" },
      "interpreter options" to { it.interpreterOptions = "-x" },
    )

    for ((field, change) in changes) {
      val settings = starter.prepare(file)!!
      withContext(Dispatchers.EDT) { change(settings.configuration as ShRunConfiguration) }

      val replacement = starter.prepare(file)!!
      assertThat(replacement).describedAs(field).isNotSameAs(settings)
      val configuration = replacement.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).describedAs(field).isEqualTo("/bin/zsh")
      assertThat(configuration.interpreterOptions).describedAs(field).isEmpty()
      assertThat(starter.edit(file)).describedAs(field).isTrue()
      assertThat(editedSettings.getAndSet(null)).describedAs(field).isSameAs(replacement)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyInAnyOrder(settings, replacement)

      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
        runManager.removeConfiguration(replacement)
      }
    }
  }

  @Test
  fun `the run configuration list uses the saved directory and the gutter uses the shell file directory`(): Unit = timeoutRunBlocking {
    val projectDirectory = LocalFileSystem.getInstance().refreshAndFindFileByPath(project.basePath!!)!!
    val scriptsDirectory = edtWriteAction { projectDirectory.createChildDirectory(this, "scripts") }
    try {
      val script = edtWriteAction {
        scriptsDirectory.createChildData(this, "build.sh").also { it.setBinaryContent("echo test\n".toByteArray()) }
      }
      val file = readAction { PsiManager.getInstance(project).findFile(script)!! }
      val dataContext = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.PSI_FILE, file).build()
      val runManager = RunManager.getInstance(project)
      setExecutableDefaultShell()
      val saved = starter.prepare(file)!!
      withContext(Dispatchers.EDT) {
        saved.name = "Build from the project directory"
        val configuration = saved.configuration as ShRunConfiguration
        configuration.scriptWorkingDirectory = projectDirectory.path
        configuration.isExecuteInTerminal = true
        runManager.makeStable(saved)
      }

      val terminalRuns = Channel<Pair<String, String>>(Channel.UNLIMITED)
      interceptTerminalRuns { _, workingDirectory, title ->
        check(terminalRuns.trySend(title to workingDirectory).isSuccess)
      }
      withContext(Dispatchers.EDT) {
        val listed = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
        assertThat(listed).isSameAs(saved)
        assertThat(listed.isTemporary).isFalse()
        FrameRunConfigurations.select(project, listed)
        ExecutionUtil.runConfiguration(listed, DefaultRunExecutor.getRunExecutorInstance())
      }
      assertThat(terminalRuns.receive()).isEqualTo(saved.name to projectDirectory.path)

      val editorSettings = Channel<RunnerAndConfigurationSettings>(Channel.UNLIMITED)
      starter.setEditorDialog(disposable) { settings, _ ->
        check(editorSettings.trySend(settings).isSuccess)
        false
      }
      val modify = ShModifyRunConfigurationAction()
      withContext(Dispatchers.EDT) {
        modify.actionPerformed(TestActionEvent.createTestEvent(modify, dataContext))
      }
      val newSettings = editorSettings.receive()
      assertThat(newSettings).isNotSameAs(saved)
      assertThat((newSettings.configuration as ShRunConfiguration).scriptWorkingDirectory).isEqualTo(scriptsDirectory.path)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(saved)

      val run = ShRunFileAction()
      withContext(Dispatchers.EDT) {
        run.actionPerformed(TestActionEvent.createTestEvent(run, dataContext))
      }
      val (title, directory) = terminalRuns.receive()
      val gutterSettings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single { it !== saved }
      assertThat(gutterSettings.isTemporary).isTrue()
      assertThat(title).isEqualTo(gutterSettings.name)
      assertThat(directory).isEqualTo(scriptsDirectory.path)
      assertThat((gutterSettings.configuration as ShRunConfiguration).scriptPath).isEqualTo(script.path)

      withContext(Dispatchers.EDT) {
        modify.actionPerformed(TestActionEvent.createTestEvent(modify, dataContext))
      }
      assertThat(editorSettings.receive()).isSameAs(gutterSettings)
      assertThat((saved.configuration as ShRunConfiguration).scriptWorkingDirectory).isEqualTo(projectDirectory.path)
    }
    finally {
      edtWriteAction { scriptsDirectory.delete(this) }
    }
  }

  @Test
  fun `switching to command mode breaks the association with the shell file`(): Unit = timeoutRunBlocking {
    setExecutableDefaultShell()
    val file = scriptFixture.get()
    val settings = starter.prepare(file)!!
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).makeStable(settings)
      val configuration = settings.configuration as ShRunConfiguration
      configuration.isExecuteScriptFile = false
      configuration.scriptText = "echo command"
    }

    assertGutterCreatesMatchingConfiguration(file, settings)
  }

  @Test
  fun `changing the script path breaks the association with the original shell file`(): Unit = timeoutRunBlocking {
    setExecutableDefaultShell()
    val file = scriptFixture.get()
    val otherFile = eligibleScriptFixture.get()
    val otherPath = readAction { otherFile.virtualFile.path }
    val settings = starter.prepare(file)!!
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).makeStable(settings)
      (settings.configuration as ShRunConfiguration).scriptPath = otherPath
    }

    assertGutterCreatesMatchingConfiguration(file, settings)
  }

  @Test
  fun `the gutter creates a configuration after the matching configuration is removed`(): Unit = timeoutRunBlocking {
    setExecutableDefaultShell()
    val file = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    withContext(Dispatchers.EDT) {
      runManager.makeStable(settings)
      runManager.removeConfiguration(settings)
    }
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()

    assertGutterCreatesMatchingConfiguration(file, settings)
  }

  @Test
  fun `the gutter runs the edited script body with the same configuration`(): Unit = timeoutRunBlocking {
    val file = scriptBodyFixture.get()
    val scriptPath = readAction { file.virtualFile.path }
    val diskPath = Path.of(scriptPath)
    val updatedBody = "echo after\n"
    val shell = setExecutableDefaultShell()
    val settings = starter.prepare(file)!!
    val runManager = RunManager.getInstance(project)
    withContext(Dispatchers.EDT) {
      settings.name = "Run edited script"
      runManager.makeStable(settings)
    }
    val terminalRun = CompletableDeferred<Triple<String, String, String>>()
    interceptTerminalRuns { command, _, title ->
      terminalRun.completeWith(runCatching { Triple(title, command, Files.readString(diskPath)) })
    }

    setText(file, updatedBody)
    assertThat(readAction { FileDocumentManager.getInstance().isDocumentUnsaved(file.viewProvider.document!!) }).isTrue()
    assertThat(Files.readString(diskPath)).isEqualTo("echo before\n")
    performGutterAction(ShRunFileAction(), file)

    val (title, command, bodyAtLaunch) = terminalRun.await()
    val osFamily = project.getEelDescriptor().osFamily
    val quotedPath = ShTerminalCommandBuilder.quotePath(scriptPath, osFamily)
    assertThat(title).isEqualTo(settings.name)
    assertThat(command).isEqualTo(ShTerminalCommandBuilder.quotePath(shell, osFamily) + " " + quotedPath)
    assertThat(bodyAtLaunch).isEqualTo(updatedBody)
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
  }

  @Test
  fun `a script file gets one temporary configuration, and a second run reuses it`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(script)!!
    try {
      assertThat(settings.isTemporary).isTrue()
      assertThat((settings.configuration as ShRunConfiguration).scriptPath).isEqualTo(script.virtualFile.path)
      assertThat(runManager.hasSettings(settings)).isTrue()
      if (runManager.shouldSetRunConfigurationFromContext()) {
        assertThat(runManager.selectedConfiguration).isSameAs(settings)
      }

      assertThat(starter.prepare(script)).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a command gets one temporary configuration with the name, and a second run reuses it`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val settings = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(settings.isTemporary).isTrue()
      assertThat(settings.name).isEqualTo("README.md: bash")
      assertThat(configuration.isExecuteScriptFile).isFalse()
      assertThat(configuration.scriptText).isEqualTo("echo test")
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory)
      assertThat(configuration.scriptTextShell).isEqualTo("bash")
      assertThat(configuration.isMarkdownCodeBlock).isTrue()

      assertThat(starter.prepareCommand("echo test", directory, "README.md: bash", "bash")).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a chat command reuses its renamed configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val renamed = starter.prepareCommand("npm test", directory, "npm test", "zsh", matchesName = false)
    withContext(Dispatchers.EDT) {
      renamed.name = "Unit tests"
    }
    try {
      assertThat(starter.prepareCommand("npm test", directory, "npm test", "zsh", matchesName = false)).isSameAs(renamed)
      assertThat(renamed.name).isEqualTo("Unit tests")
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(renamed)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(renamed)
      }
    }
  }

  @Test
  fun `a Markdown command does not reuse its renamed configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val renamed = starter.prepareCommand("npm test", directory, "README.md: bash", "bash")
    withContext(Dispatchers.EDT) {
      renamed.name = "Unit tests"
    }
    val settings = starter.prepareCommand("npm test", directory, "README.md: bash", "bash")
    try {
      assertThat(settings).isNotSameAs(renamed)
      assertThat(settings.name).isEqualTo("README.md: bash")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
        runManager.removeConfiguration(renamed)
      }
    }
  }

  @Test
  fun `a command gets a new temporary configuration after a removal of its saved configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val removed = starter.prepareCommand("npm test", directory, "npm test", "zsh")
    withContext(Dispatchers.EDT) {
      runManager.makeStable(removed)
      runManager.removeConfiguration(removed)
    }

    val settings = starter.prepareCommand("npm test", directory, "npm test", "zsh")
    try {
      assertThat(settings).isNotSameAs(removed)
      assertThat(settings.isTemporary).isTrue()
      assertThat(settings.name).isEqualTo("npm test")
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a repeated Markdown command stays when the temporary configuration limit is exceeded`(): Unit = timeoutRunBlocking {
    val limit = "temporary.configurations.limit"
    val previousLimit = AdvancedSettings.getInt(limit)
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    withContext(Dispatchers.EDT) { AdvancedSettings.setInt(limit, 2) }
    try {
      val first = starter.prepareCommand("echo first", directory, "README.md: bash", "bash")
      val second = starter.prepareCommand("echo second", directory, "README.md: bash", "bash")
      assertThat(starter.prepareCommand("echo first", directory, "README.md: bash", "bash")).isSameAs(first)

      val third = starter.prepareCommand("echo third", directory, "README.md: bash", "bash")

      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyInAnyOrder(first, third)
      assertThat(runManager.hasSettings(second)).isFalse()
    }
    finally {
      withContext(Dispatchers.EDT) { AdvancedSettings.setInt(limit, previousLimit) }
    }
  }

  @Test
  fun `the same command in another Markdown file gets its own configuration`(): Unit = timeoutRunBlocking {
    val directory = project.basePath!!
    val readme = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    val contributing = starter.prepareCommand("echo test", directory, "CONTRIBUTING.md: bash", "bash")

    assertThat(contributing).isNotSameAs(readme)
    assertThat(contributing.name).isEqualTo("CONTRIBUTING.md: bash")
    assertThat(starter.prepareCommand("echo test", directory, "CONTRIBUTING.md: bash", "bash")).isSameAs(contributing)
  }

  @Test
  fun `the API of the frontend adds the command configuration to the project of the id`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val command = "  echo api\n\n  echo done\n"
    service<ShRunConfigurationStarterApi>().addCommand(project.projectId(), command, directory, "echo api", "bash", matchesName = false)
    val settings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(settings.isTemporary).isTrue()
      assertThat(configuration.isMarkdownCodeBlock).isTrue()
      assertThat(configuration.scriptText).isEqualTo(command)
      assertThat(configuration.scriptTextShell).isEqualTo("bash")
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `matching code block requests reuse one configuration through the frontend API`(): Unit = timeoutRunBlocking {
    val api = service<ShRunConfigurationStarterApi>()
    val projectId = project.projectId()
    val directory = project.basePath!!
    val runManager = RunManager.getInstance(project)
    val type = ShConfigurationType.getInstance()

    api.addCommand(projectId, "npm test", directory, "npm test", "zsh", matchesName = false)
    val first = runManager.getConfigurationSettingsList(type).single()
    try {
      api.addCommand(projectId, "npm test", directory, "npm test", "zsh", matchesName = false)

      assertThat(runManager.getConfigurationSettingsList(type).single()).isSameAs(first)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(first)
      }
    }
  }

  @Test
  fun `a command does not reuse a matching configuration that it did not create`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val name = "echo test"
    val userSettings = runManager.createConfiguration(name, ShConfigurationType.getInstance())
    val userConfiguration = userSettings.configuration as ShRunConfiguration
    userConfiguration.isExecuteScriptFile = false
    userConfiguration.isExecuteInTerminal = true
    userConfiguration.scriptText = "echo test"
    userConfiguration.scriptTextShell = "bash"
    userConfiguration.scriptWorkingDirectory = directory
    userConfiguration.envData = EnvironmentVariablesData.DEFAULT
    userConfiguration.beforeRunTasks = emptyList<BeforeRunTask<*>>()
    withContext(Dispatchers.EDT) {
      runManager.addConfiguration(userSettings)
    }
    val settings = starter.prepareCommand("echo test", directory, name, "bash")
    try {
      assertThat(settings).isNotSameAs(userSettings)
      assertThat(settings.isTemporary).isTrue()
      assertThat(settings.name).isEqualTo("echo test (1)")
      assertThat(starter.prepareCommand("echo test", directory, name, "bash")).isSameAs(settings)
      assertThat((settings.configuration as ShRunConfiguration).isExecuteInTerminal).isTrue()
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyInAnyOrder(userSettings, settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
        runManager.removeConfiguration(userSettings)
      }
    }
  }

  @Test
  fun `a code block gets a new configuration after a command or run kind change`(): Unit = timeoutRunBlocking {
    val changes = mapOf<String, (ShRunConfiguration) -> Unit>(
      "changed command" to { it.scriptText = "npm run lint" },
      "script file mode" to { it.isExecuteScriptFile = true },
    )
    val command = "npm test"
    val directory = project.basePath!!
    val runManager = RunManager.getInstance(project)
    val type = ShConfigurationType.getInstance()
    val api = service<ShRunConfigurationStarterApi>()
    val projectId = project.projectId()
    for ((change, apply) in changes) {
      api.addCommand(projectId, command, directory, command, "zsh", matchesName = false)
      val original = runManager.getConfigurationSettingsList(type).single()
      withContext(Dispatchers.EDT) {
        apply(original.configuration as ShRunConfiguration)
      }

      api.addCommand(projectId, command, directory, command, "zsh", matchesName = false)

      val configurations = runManager.getConfigurationSettingsList(type)
      assertThat(configurations).describedAs(change).hasSize(2).contains(original)
      val replacement = configurations.single { it !== original }
      val configuration = replacement.configuration as ShRunConfiguration
      assertThat(replacement.isTemporary).describedAs(change).isTrue()
      assertThat(configuration.isExecuteScriptFile).describedAs(change).isFalse()
      assertThat(configuration.scriptText).describedAs(change).isEqualTo(command)

      withContext(Dispatchers.EDT) { configurations.forEach(runManager::removeConfiguration) }
    }
  }

  @Test
  fun `a Markdown block gets a new configuration when the saved command changes`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val name = "README.md: bash"
    val edited = starter.prepareCommand("pwd", directory, name, "bash")
    val editedConfiguration = edited.configuration as ShRunConfiguration
    withContext(Dispatchers.EDT) {
      runManager.makeStable(edited)
      editedConfiguration.scriptText = "pwd -P"
    }

    val replacement = starter.prepareCommand("pwd", directory, name, "bash")

    assertThat(replacement).isNotSameAs(edited)
    assertThat(replacement.isTemporary).isTrue()
    assertThat((replacement.configuration as ShRunConfiguration).scriptText).isEqualTo("pwd")
    assertThat(editedConfiguration.scriptText).isEqualTo("pwd -P")
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyInAnyOrder(edited, replacement)
  }

  @Test
  fun `a Markdown block gets a new configuration when its saved configuration switches to script file mode`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val name = "README.md: bash"
    val script = scriptFixture.get()
    val scriptPath = readAction { script.virtualFile.path }
    val edited = starter.prepareCommand("pwd", directory, name, "bash")
    val editedConfiguration = edited.configuration as ShRunConfiguration
    withContext(Dispatchers.EDT) {
      runManager.makeStable(edited)
      editedConfiguration.scriptPath = scriptPath
      editedConfiguration.isExecuteScriptFile = true
    }

    val replacement = starter.prepareCommand("pwd", directory, name, "bash")

    assertThat(replacement).isNotSameAs(edited)
    assertThat(replacement.isTemporary).isTrue()
    val replacementConfiguration = replacement.configuration as ShRunConfiguration
    assertThat(replacementConfiguration.isExecuteScriptFile).isFalse()
    assertThat(replacementConfiguration.scriptText).isEqualTo("pwd")
    assertThat(editedConfiguration.isExecuteScriptFile).isTrue()
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyInAnyOrder(edited, replacement)
  }

  @Test
  fun `a command configuration runs in the terminal without the environment and the before-run tasks of the template`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val template = runManager.getConfigurationTemplate(ShConfigurationType.getInstance()).configuration as ShRunConfiguration
    val templateTasks = listOf(enabledBeforeRunTask())
    val templateEnvData = EnvironmentVariablesData.create(mapOf("FROM_TEMPLATE" to "1"), false)
    val oldExecuteInTerminal = template.isExecuteInTerminal
    val oldEnvData = template.envData
    val oldTasks = template.beforeRunTasks
    template.isExecuteInTerminal = false
    template.envData = templateEnvData
    template.beforeRunTasks = templateTasks
    try {
      val settings = starter.prepareCommand("echo template", directory, "README.md: bash", "bash")
      try {
        val configuration = settings.configuration as ShRunConfiguration
        assertThat(configuration.isExecuteInTerminal).isTrue()
        assertThat(configuration.envData).isEqualTo(EnvironmentVariablesData.DEFAULT)
        assertThat(configuration.beforeRunTasks).isEmpty()

        assertThat(template.isExecuteInTerminal).isFalse()
        assertThat(template.envData).isEqualTo(templateEnvData)
        assertThat(template.beforeRunTasks).isEqualTo(templateTasks)
      }
      finally {
        withContext(Dispatchers.EDT) {
          runManager.removeConfiguration(settings)
        }
      }
    }
    finally {
      template.isExecuteInTerminal = oldExecuteInTerminal
      template.envData = oldEnvData
      template.beforeRunTasks = oldTasks
    }
  }

  @Test
  fun `a command does not reuse its configuration with a changed run in the terminal, environment or before-run task`(): Unit = timeoutRunBlocking {
    val changes = mapOf<String, (ShRunConfiguration) -> Unit>(
      "no terminal" to { it.isExecuteInTerminal = false },
      "an environment variable" to { it.envData = EnvironmentVariablesData.create(mapOf("CHANGED" to "1"), true) },
      "no parent environment" to { it.envData = EnvironmentVariablesData.create(emptyMap(), false) },
      "a before-run task" to { it.beforeRunTasks = listOf(enabledBeforeRunTask()) },
    )
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    for ((change, apply) in changes) {
      val changed = starter.prepareCommand("echo changed", directory, "README.md: bash", "bash")
      val configuration = changed.configuration as ShRunConfiguration
      apply(configuration)
      val expectedState = configuration.clone() as ShRunConfiguration
      val settings = starter.prepareCommand("echo changed", directory, "README.md: bash", "bash")
      try {
        assertThat(settings).describedAs(change).isNotSameAs(changed)
        assertThat(configuration.isExecuteInTerminal).describedAs(change).isEqualTo(expectedState.isExecuteInTerminal)
        assertThat(configuration.envData).describedAs(change).isEqualTo(expectedState.envData)
        assertThat(configuration.beforeRunTasks).describedAs(change).isEqualTo(expectedState.beforeRunTasks)
      }
      finally {
        withContext(Dispatchers.EDT) {
          runManager.removeConfiguration(settings)
          runManager.removeConfiguration(changed)
        }
      }
    }
  }

  @Test
  fun `a command from the old directory does not reuse its configuration with an edited directory`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val edited = starter.prepareCommand("npm test", directory, "npm test", "zsh")
    (edited.configuration as ShRunConfiguration).scriptWorkingDirectory = Path.of(directory).parent.toString()

    val settings = starter.prepareCommand("npm test", directory, "npm test", "zsh")
    try {
      assertThat(settings).isNotSameAs(edited)
      assertThat(settings.name).isEqualTo("npm test (1)")
      assertThat((settings.configuration as ShRunConfiguration).scriptWorkingDirectory).isEqualTo(directory)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
        runManager.removeConfiguration(edited)
      }
    }
  }

  @Test
  fun `a command from the new directory reuses its configuration with an edited directory, and a run uses the new directory`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val newDirectory = Path.of(project.basePath!!).parent.toString()
    val edited = starter.prepareCommand("npm test", project.basePath!!, "npm test", "zsh")
    (edited.configuration as ShRunConfiguration).scriptWorkingDirectory = newDirectory
    val terminalRun = CompletableDeferred<String>()
    interceptTerminalRuns { _, workingDirectory, _ -> terminalRun.complete(workingDirectory) }
    try {
      assertThat(starter.prepareCommand("npm test", newDirectory, "npm test", "zsh")).isSameAs(edited)
      withContext(Dispatchers.EDT) {
        ExecutionUtil.runConfiguration(edited, DefaultRunExecutor.getRunExecutorInstance())
      }
      assertThat(terminalRun.await()).isEqualTo(newDirectory)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(edited)
      }
    }
  }

  @Test
  fun `a command configuration with a shell that no terminal tab gives matches no run`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val edited = starter.prepareCommand("npm test", directory, "npm test", "zsh")
    (edited.configuration as ShRunConfiguration).scriptTextShell = "fish"

    val runs = listOf("bash", "sh", "zsh", "fish", "pwsh").map { tabShell ->
      starter.prepareCommand("npm test", directory, "npm test", ShCommandShell.of(tabShell))
    }
    try {
      assertThat(runs).doesNotContain(edited)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runs.distinct().forEach(runManager::removeConfiguration)
        runManager.removeConfiguration(edited)
      }
    }
  }

  @Test
  fun `parallel runs of one command get one configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val settings = (1..PARALLEL_RUNS).map {
      async(Dispatchers.Default) { starter.prepareCommand("echo parallel", directory, "README.md: bash", "bash") }
    }.awaitAll()
    try {
      assertThat(settings.distinct()).hasSize(1)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings.first())
      assertThat(settings.first().name).isEqualTo("README.md: bash")
    }
    finally {
      withContext(Dispatchers.EDT) {
        settings.distinct().forEach(runManager::removeConfiguration)
      }
    }
  }

  @Test
  fun `parallel runs of one script file get one configuration`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = (1..PARALLEL_RUNS).map {
      async(Dispatchers.Default) { starter.prepare(script)!! }
    }.awaitAll()
    try {
      assertThat(settings.distinct()).hasSize(1)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings.first())
    }
    finally {
      withContext(Dispatchers.EDT) {
        settings.distinct().forEach(runManager::removeConfiguration)
      }
    }
  }

  @Test
  fun `the same command in another shell gets its own configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val name = "echo test"
    val bash = starter.prepareCommand("echo test", directory, name, "bash")
    val zsh = starter.prepareCommand("echo test", directory, name, "zsh")
    val defaultShell = starter.prepareCommand("echo test", directory, name, null)
    try {
      assertThat(listOf(bash, zsh, defaultShell)).doesNotHaveDuplicates()
      assertThat((zsh.configuration as ShRunConfiguration).scriptTextShell).isEqualTo("zsh")
      assertThat((defaultShell.configuration as ShRunConfiguration).scriptTextShell).isEmpty()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(bash)
        runManager.removeConfiguration(zsh)
        runManager.removeConfiguration(defaultShell)
      }
    }
  }

  @Test
  fun `moving a Markdown file keeps its configuration when the run uses the project directory`(): Unit = timeoutRunBlocking {
    val markdown = projectDirectoryMarkdownFixture.get()
    val file = readAction { markdown.virtualFile }
    val projectDirectories = BaseProjectDirectories.getInstance(project)
    val originalDirectory = readAction { requireNotNull(projectDirectories.getBaseDirectoryFor(file)?.canonicalPath) }
    val original = starter.prepareCommand("pwd", originalDirectory, "${file.name}: bash", "bash")

    moveMarkdownFile(file)

    val (projectDirectory, fileDirectory) = readAction {
      requireNotNull(projectDirectories.getBaseDirectoryFor(file)?.canonicalPath) to file.parent.canonicalPath
    }
    assertThat(projectDirectory).isEqualTo(originalDirectory).isNotEqualTo(fileDirectory)
    assertThat(starter.prepareCommand("pwd", projectDirectory, "${file.name}: bash", "bash")).isSameAs(original)
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance()))
      .singleElement().isSameAs(original)
  }

  @Test
  fun `moving a Markdown file gives it a new configuration when the run uses the file directory`(): Unit = timeoutRunBlocking {
    val markdown = fileDirectoryMarkdownFixture.get()
    val file = readAction { markdown.virtualFile }
    val originalDirectory = readAction { requireNotNull(file.parent.canonicalPath) }
    val original = starter.prepareCommand("pwd", originalDirectory, "${file.name}: bash", "bash")

    moveMarkdownFile(file)

    val newDirectory = readAction { requireNotNull(file.parent.canonicalPath) }
    assertThat(newDirectory).isNotEqualTo(originalDirectory)
    val moved = starter.prepareCommand("pwd", newDirectory, "${file.name}: bash", "bash")

    assertThat(moved).isNotSameAs(original)
    assertThat((moved.configuration as ShRunConfiguration).scriptWorkingDirectory).isEqualTo(newDirectory)
    assertThat((original.configuration as ShRunConfiguration).scriptWorkingDirectory).isEqualTo(originalDirectory)
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance()))
      .containsExactlyInAnyOrder(original, moved)
  }

  @Test
  fun `editing text around a Markdown block keeps its configuration`(): Unit = timeoutRunBlocking {
    val file = editedMarkdownFixture.get()
    val (originalText, directory) = readAction { file.text to requireNotNull(file.virtualFile.parent.canonicalPath) }
    val injectionManager = InjectedLanguageManager.getInstance(project)

    suspend fun prepareBlock(): RunnerAndConfigurationSettings {
      val command = readAction {
        val element = requireNotNull(injectionManager.findInjectedElementAt(file, file.text.indexOf("pwd")))
        element.containingFile.text.trimEnd()
      }
      return starter.prepareCommand(command, directory, "edited.md: bash", "bash")
    }

    val original = prepareBlock()
    assertThat((original.configuration as ShRunConfiguration).scriptText).isEqualTo("pwd")

    val textWithHeading = "# Working directory\n\n$originalText"
    setText(file, textWithHeading)
    assertThat(prepareBlock()).isSameAs(original)

    setText(file, "$textWithHeading\nThe command prints the working directory.\n")
    assertThat(prepareBlock()).isSameAs(original)
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance()))
      .singleElement().isSameAs(original)
  }

  private suspend fun moveMarkdownFile(file: VirtualFile) {
    edtWriteAction {
      val directory = file.parent.createChildDirectory(this, "moved-${file.nameWithoutExtension}")
      file.move(this, directory)
    }
  }

  @Test
  fun `the same command in another working directory gets its own configuration`(): Unit = timeoutRunBlocking {
    val directory = project.basePath!!
    val otherDirectory = Path.of(directory, "build").toString()
    val first = starter.prepareCommand("pwd", directory, "pwd", "bash")
    val second = starter.prepareCommand("pwd", otherDirectory, "pwd", "bash")
    try {
      assertThat(second).isNotSameAs(first)
      assertThat((second.configuration as ShRunConfiguration).scriptWorkingDirectory).isEqualTo(otherDirectory)
      assertThat((first.configuration as ShRunConfiguration).scriptWorkingDirectory).isEqualTo(directory)
      assertThat(starter.prepareCommand("pwd", otherDirectory, "pwd", "bash")).isSameAs(second)
    }
    finally {
      withContext(Dispatchers.EDT) {
        RunManager.getInstance(project).removeConfiguration(first)
        RunManager.getInstance(project).removeConfiguration(second)
      }
    }
  }

  @Test
  fun `a command from a tab of another shell gets an empty shell and runs in the default shell of the terminal`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val shellOfRun = CompletableDeferred<String?>()
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(ShRunner::class.java, object : ShRunner {
      override fun isAvailable(project: Project): Boolean = true

      override fun run(project: Project, command: String, workingDirectory: String, title: String, activateToolWindow: Boolean) {
        shellOfRun.completeExceptionally(AssertionError("The run gave no shell argument"))
      }

      override fun run(project: Project, command: String, workingDirectory: String, title: String, activateToolWindow: Boolean, shell: String?) {
        shellOfRun.complete(shell)
      }
    }, disposable)
    val settings = starter.prepareCommand("echo test", project.basePath!!, "echo test", ShCommandShell.of("fish"))
    try {
      assertThat((settings.configuration as ShRunConfiguration).scriptTextShell).isEmpty()
      withContext(Dispatchers.EDT) {
        ExecutionUtil.runConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())
      }
      assertThat(shellOfRun.await()).isNull()
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `another command of the same file gets a unique name`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val first = starter.prepareCommand("echo test\necho one", directory, "echo test", "bash")
    val second = starter.prepareCommand("echo test\necho two", directory, "echo test", "bash")
    try {
      assertThat(second).isNotSameAs(first)
      assertThat(first.name).isEqualTo("echo test")
      assertThat(second.name).isEqualTo("echo test (1)")
      assertThat(starter.prepareCommand("echo test\necho two", directory, "echo test", "bash")).isSameAs(second)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(first)
        runManager.removeConfiguration(second)
      }
    }
  }

  @Test
  fun `a file of another language with a shebang gets a configuration with the interpreter of the shebang`(): Unit = timeoutRunBlocking {
    val file = shebangFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(settings.isTemporary).isTrue()
      assertThat(settings.name).isEqualTo("hello.py")
      assertThat(configuration.isExecuteScriptFile).isTrue()
      assertThat(configuration.isExecuteInTerminal).isTrue()
      assertThat(configuration.scriptPath).isEqualTo(file.virtualFile.path)
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(file.virtualFile.parent.path)
      assertThat(configuration.interpreterPath).isEqualTo("/usr/bin/env")
      assertThat(configuration.interpreterOptions).isEqualTo("python3")

      assertThat(starter.prepare(file)).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `the first gutter run of a file of another language with a shebang uses the terminal`(): Unit = timeoutRunBlocking {
    val file = shebangFixture.get()
    val (scriptPath, directory) = readAction { file.virtualFile.path to file.virtualFile.parent.path }
    val terminalRun = CompletableDeferred<Triple<String, String, String>>()
    interceptTerminalRuns { command, workingDirectory, title ->
      terminalRun.complete(Triple(command, workingDirectory, title))
    }
    val runManager = RunManager.getInstance(project)
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()

    performGutterAction(ShRunFileAction(), file)

    val (command, workingDirectory, title) = terminalRun.await()
    val osFamily = project.getEelDescriptor().osFamily
    val interpreter = ShTerminalCommandBuilder.quotePath("/usr/bin/env", osFamily)
    val script = ShTerminalCommandBuilder.quotePath(scriptPath, osFamily)
    assertThat(command).isEqualTo("$interpreter python3 $script")
    assertThat(workingDirectory).isEqualTo(directory)
    assertThat(title).isEqualTo("hello.py")
    val settings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
    assertThat(settings.isTemporary).isTrue()
    assertThat((settings.configuration as ShRunConfiguration).isExecuteInTerminal).isTrue()
  }

  @Test
  fun `the file context menu offers no Shell Script configuration for a file of another language with a shebang`(): Unit = timeoutRunBlocking {
    val file = shebangFixture.get()
    val producer = RunConfigurationProducer.EP_NAME.extensionList.single { it.configurationType == ShConfigurationType.getInstance() }

    readAction {
      assertThat(file).isNotInstanceOf(ShFile::class.java)
      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      assertThat(producer.findOrCreateConfigurationFromContext(context)).isNull()
    }

    val settings = starter.prepare(file)!!
    assertThat(RunManager.getInstance(project).hasSettings(settings)).isTrue()
    readAction {
      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      assertThat(producer.findExistingConfiguration(context)).isNull()
      assertThat(producer.findOrCreateConfigurationFromContext(context)).isNull()
    }
  }

  @Test
  fun `a file of another language takes the first word of a long shebang as the interpreter`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(longShebangFixture.get())!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.interpreterPath).isEqualTo("/usr/bin/env")
      assertThat(configuration.interpreterOptions).isEqualTo("-S uv run --script")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a saved configuration with the script path, parent directory, and interpreter of a file of another language matches the file`(): Unit = timeoutRunBlocking {
    val file = matchingShebangFixture.get()
    val (path, directory) = readAction { file.virtualFile.path to file.virtualFile.parent.path }
    val runManager = RunManager.getInstance(project)
    val saved = withContext(Dispatchers.EDT) {
      runManager.createConfiguration("Run the Python tool", ShConfigurationType.getInstance()).also {
        val configuration = it.configuration as ShRunConfiguration
        configuration.isExecuteScriptFile = true
        configuration.scriptPath = path
        configuration.scriptWorkingDirectory = directory
        configuration.interpreterPath = "/usr/bin/env"
        configuration.interpreterOptions = "python3"
        runManager.addConfiguration(it)
      }
    }

    assertThat(starter.prepare(file)).isSameAs(saved)
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(saved)
  }

  @Test
  fun `command mode breaks the association with a file of another language`(): Unit = timeoutRunBlocking {
    val file = matchingShebangFixture.get()
    val settings = starter.prepare(file)!!
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).makeStable(settings)
      val configuration = settings.configuration as ShRunConfiguration
      configuration.isExecuteScriptFile = false
      configuration.scriptText = "python3 matching.py"
    }

    assertGutterCreatesMatchingConfiguration(file, settings)
  }

  @Test
  fun `another script path breaks the association with a file of another language`(): Unit = timeoutRunBlocking {
    val file = matchingShebangFixture.get()
    val otherPath = readAction { shebangFixture.get().virtualFile.path }
    val settings = starter.prepare(file)!!
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).makeStable(settings)
      (settings.configuration as ShRunConfiguration).scriptPath = otherPath
    }

    assertGutterCreatesMatchingConfiguration(file, settings)
  }

  @Test
  fun `another working directory breaks the association with a file of another language`(): Unit = timeoutRunBlocking {
    val file = matchingShebangFixture.get()
    val settings = starter.prepare(file)!!
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).makeStable(settings)
      (settings.configuration as ShRunConfiguration).scriptWorkingDirectory = project.basePath!!
    }

    assertGutterCreatesMatchingConfiguration(file, settings)
  }

  @Test
  fun `another interpreter breaks the association with a file of another language`(): Unit = timeoutRunBlocking {
    val file = matchingShebangFixture.get()
    val settings = starter.prepare(file)!!
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).makeStable(settings)
      (settings.configuration as ShRunConfiguration).interpreterOptions = "python3.12"
    }

    assertGutterCreatesMatchingConfiguration(file, settings)
  }

  @Test
  fun `a file of another language loses its gutter icon after a removal of the shebang and keeps its configuration`(): Unit = timeoutRunBlocking {
    val file = removedShebangFixture.get()
    val settings = starter.prepare(file)!!
    assertThat(readAction { ShRunLineMarkerContributor().getInfo(file.findElementAt(0)!!) }).isNotNull()

    setText(file, "print(1)\n")

    assertThat(readAction { ShRunLineMarkerContributor().getInfo(file.findElementAt(0)!!) }).isNull()
    assertThat(readAction { starter.canConfigure(file) }).isFalse()
    assertThat(starter.prepare(file)).isNull()
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
  }

  @Test
  fun `a change of the shebang of a file of another language gives a new configuration`(): Unit = timeoutRunBlocking {
    val file = temporaryShebangFixture.get()
    val settings = starter.prepare(file)!!
    setText(file, "#!/usr/bin/env ruby\nputs 1\n")

    val replacement = starter.prepare(file)!!

    assertThat(replacement).isNotSameAs(settings)
    val configuration = replacement.configuration as ShRunConfiguration
    assertThat(configuration.interpreterPath).isEqualTo("/usr/bin/env")
    assertThat(configuration.interpreterOptions).isEqualTo("ruby")
    assertThat((settings.configuration as ShRunConfiguration).interpreterOptions).isEqualTo("python3")
  }

  @Test
  fun `a saved configuration of a file keeps its interpreter after a change of the shebang`(): Unit = timeoutRunBlocking {
    val file = savedShebangFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      withContext(Dispatchers.EDT) {
        runManager.makeStable(settings)
      }
      setText(file, "#!/usr/bin/env ruby\nputs 1\n")

      assertThat(starter.prepare(file)).isNotSameAs(settings)
      assertThat((settings.configuration as ShRunConfiguration).interpreterOptions).isEqualTo("python3")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  fun `a shell file takes the last word of its shebang as the option when the word has no path separator`(): Unit = timeoutRunBlocking {
    val env = starter.prepare(envShellFixture.get())!!.configuration as ShRunConfiguration
    assertThat(env.interpreterPath).isEqualTo("/usr/bin/env")
    assertThat(env.interpreterOptions).isEqualTo("bash")

    val long = starter.prepare(longShellShebangFixture.get())!!.configuration as ShRunConfiguration
    assertThat(long.interpreterPath).isEqualTo("/usr/bin/env -S uv run")
    assertThat(long.interpreterOptions).isEqualTo("--script")
  }

  @Test
  fun `a change of the shebang of a shell file gives a new configuration`(): Unit = timeoutRunBlocking {
    val file = temporaryShellFixture.get()
    val settings = starter.prepare(file)!!
    assertThat((settings.configuration as ShRunConfiguration).interpreterPath).isEqualTo("/bin/bash")
    setText(file, "#!/bin/zsh -e\necho 1\n")

    val replacement = starter.prepare(file)!!

    assertThat(replacement).isNotSameAs(settings)
    val configuration = replacement.configuration as ShRunConfiguration
    assertThat(configuration.interpreterPath).isEqualTo("/bin/zsh")
    assertThat(configuration.interpreterOptions).isEqualTo("-e")
    assertThat((settings.configuration as ShRunConfiguration).interpreterPath).isEqualTo("/bin/bash")
  }

  @Test
  fun `the gutter reuses a configuration from the context menu until a change of the shebang`(): Unit = timeoutRunBlocking {
    val file = contextShellFixture.get()
    val settings = readAction {
      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      RunConfigurationProducer.EP_NAME.extensionList
        .single { it.configurationType == ShConfigurationType.getInstance() }
        .createConfigurationFromContext(context)!!.configurationSettings
    }
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).setTemporaryConfiguration(settings)
    }
    assertThat(starter.prepare(file)).isSameAs(settings)
    setText(file, "#!/bin/zsh -e\necho 1\n")

    val replacement = starter.prepare(file)!!

    assertThat(replacement).isNotSameAs(settings)
    val configuration = replacement.configuration as ShRunConfiguration
    assertThat(configuration.interpreterPath).isEqualTo("/bin/zsh")
    assertThat(configuration.interpreterOptions).isEqualTo("-e")
  }

  @Test
  fun `the gutter reuses a configuration from the context menu of a shell file without a shebang`(): Unit = timeoutRunBlocking {
    val file = scriptFixture.get()
    val settings = readAction {
      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      RunConfigurationProducer.EP_NAME.extensionList
        .single { it.configurationType == ShConfigurationType.getInstance() }
        .createConfigurationFromContext(context)!!.configurationSettings
    }
    withContext(Dispatchers.EDT) {
      RunManager.getInstance(project).setTemporaryConfiguration(settings)
    }
    val configuration = settings.configuration as ShRunConfiguration
    assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
    assertThat(configuration.interpreterOptions).isEmpty()

    assertThat(starter.prepare(file)).isSameAs(settings)
  }

  @Test
  fun `the context menu finds the configuration of a shell file only with the interpreter of the file`(): Unit = timeoutRunBlocking {
    val file = contextMenuShellFixture.get()
    val producer = RunConfigurationProducer.EP_NAME.extensionList.single { it.configurationType == ShConfigurationType.getInstance() }
    val settings = starter.prepare(file)!!
    val configuration = settings.configuration as ShRunConfiguration
    val changes = mapOf<String, () -> Unit>(
      "interpreter" to { configuration.interpreterPath = "/bin/zsh" },
      "interpreter options" to { configuration.interpreterOptions = "-x" },
    )

    for ((field, change) in changes) {
      withContext(Dispatchers.EDT) {
        configuration.interpreterPath = "/bin/bash"
        configuration.interpreterOptions = "-e"
      }
      readAction {
        val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
        assertThat(producer.findExistingConfiguration(context)).describedAs(field).isSameAs(settings)
      }

      withContext(Dispatchers.EDT) { change() }

      readAction {
        val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
        assertThat(producer.findExistingConfiguration(context)).describedAs(field).isNull()
      }
    }
  }

  @Test
  fun `the context menu finds a shell file without a shebang without resolving the default shell`(): Unit = timeoutRunBlocking {
    val file = scriptFixture.get()
    val producer = RunConfigurationProducer.EP_NAME.extensionList.single { it.configurationType == ShConfigurationType.getInstance() }
    val settings = starter.prepare(file)!!
    val calls = defaultShell.calls.get()

    val existing = readAction {
      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      producer.findExistingConfiguration(context)
    }

    assertThat(existing).isSameAs(settings)
    assertThat(defaultShell.calls.get()).describedAs("calls of the default shell").isEqualTo(calls)
  }

  @Test
  fun `a removal of the shebang of a shell file gives a new configuration with the default shell`(): Unit = timeoutRunBlocking {
    val file = noShebangShellFixture.get()
    val settings = starter.prepare(file)!!
    assertThat((settings.configuration as ShRunConfiguration).interpreterOptions).isEqualTo("-e")
    setText(file, "echo 1\n")

    val replacement = starter.prepare(file)!!

    assertThat(replacement).isNotSameAs(settings)
    val configuration = replacement.configuration as ShRunConfiguration
    assertThat(configuration.interpreterPath).isEqualTo(FAKE_DEFAULT_SHELL)
    assertThat(configuration.interpreterOptions).isEmpty()
  }

  @Test
  fun `a saved configuration of a shell file keeps its interpreter after a change of the shebang`(): Unit = timeoutRunBlocking {
    val file = savedShellFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(file)!!
    try {
      withContext(Dispatchers.EDT) {
        runManager.makeStable(settings)
      }
      setText(file, "#!/bin/zsh\necho 1\n")

      assertThat(starter.prepare(file)).isNotSameAs(settings)
      assertThat((settings.configuration as ShRunConfiguration).interpreterPath).isEqualTo("/bin/bash")
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a Windows batch file gets a cmd configuration, and a second run reuses it`(): Unit = timeoutRunBlocking {
    val file = batchFixture.get()
    val runManager = RunManager.getInstanceAsync(project)
    val settings = starter.prepare(file)!!
    try {
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(settings.isTemporary).isTrue()
      assertThat(settings.name).isEqualTo("starter.bat")
      assertThat(configuration.isExecuteScriptFile).isTrue()
      assertThat(configuration.scriptPath).isEqualTo(file.virtualFile.path)
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(file.virtualFile.parent.path)
      assertThat(configuration.interpreterPath).isEqualTo(cmdInterpreter())
      assertThat(configuration.interpreterOptions).isEqualTo(CMD_OPTIONS)
      configuration.checkConfiguration()

      assertThat(starter.prepare(file)).isSameAs(settings)
      assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  /**
   * The gutter gives a batch file on a network share the directory of the file, a UNC path, as its working directory.
   * cmd does not support it, so the check and the run reject the configuration. A working directory on a drive makes it run.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `the configuration of a batch file on a network share fails until it gets a working directory on a drive`(): Unit =
    timeoutRunBlocking {
      val local = batchFixture.get().virtualFile
      val uncFile = withContext(Dispatchers.IO) { localhostUncFile(local, disposable) }
      val file = readAction { PsiManager.getInstance(project).findFile(uncFile)!! }
      assertThat(readAction { starter.canConfigure(file) }).isTrue()

      val configuration = starter.prepare(file)!!.configuration as ShRunConfiguration

      assertThat(configuration.scriptPath).isEqualTo(uncFile.path)
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(uncFile.parent.path)
      assertThatThrownBy { configuration.checkConfiguration() }.hasMessage(ShBundle.message("sh.run.batch.unc.working.directory"))
      assertThatThrownBy {
        ShRunConfigurationProfileState(project, configuration).execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
      }.hasMessage(ShBundle.message("sh.run.batch.unc.working.directory"))

      configuration.scriptWorkingDirectory = local.parent.path
      configuration.checkConfiguration()
    }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `the file context menu offers a cmd configuration for a Windows batch file and finds the configuration of the gutter`(): Unit = timeoutRunBlocking {
    val file = batchFixture.get()
    val runManager = RunManager.getInstanceAsync(project)
    val producer = RunConfigurationProducer.EP_NAME.extensionList.single { it.configurationType == ShConfigurationType.getInstance() }
    // The template asks for the default shell, so the test creates it before the read action.
    withContext(Dispatchers.IO) {
      runManager.getConfigurationTemplate(ShConfigurationType.getInstance())
    }

    val offered = readAction {
      assertThat(file).isNotInstanceOf(ShFile::class.java)
      val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
      producer.createConfigurationFromContext(context)!!.configurationSettings
    }

    val configuration = offered.configuration as ShRunConfiguration
    assertThat(offered.name).isEqualTo("starter.bat")
    assertThat(configuration.isExecuteScriptFile).isTrue()
    assertThat(configuration.scriptPath).isEqualTo(file.virtualFile.path)
    assertThat(configuration.scriptWorkingDirectory).isEqualTo(file.virtualFile.parent.path)
    assertThat(configuration.interpreterPath).isEqualTo(cmdInterpreter())
    assertThat(configuration.interpreterOptions).isEqualTo(CMD_OPTIONS)

    val settings = starter.prepare(file)!!
    try {
      readAction {
        val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
        assertThat(producer.findExistingConfiguration(context)).isSameAs(settings)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  @OptIn(EelDelicateApi::class)
  @Suppress("VisibleToClassesUsage")
  fun `in a project with a Linux environment, the gutter and the context menu create no configuration for a batch file`(): Unit = timeoutRunBlocking {
    val file = batchFixture.get()
    val producer = RunConfigurationProducer.EP_NAME.extensionList.single { it.configurationType == ShConfigurationType.getInstance() }
    withContext(Dispatchers.IO) {
      RunManager.getInstanceAsync(project).getConfigurationTemplate(ShConfigurationType.getInstance())
    }
    project.setEelDescriptor(LINUX)
    try {
      readAction {
        assertThat(starter.canConfigure(file)).isFalse()
        val context = ConfigurationContext.createEmptyContextForLocation(PsiLocation(file))
        assertThat(producer.findOrCreateConfigurationFromContext(context)).isNull()
      }
      assertThat(starter.prepare(file)).isNull()
      assertThat(RunManager.getInstanceAsync(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
    }
    finally {
      project.setEelDescriptor(LocalEelDescriptor)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `the gutter runs a Windows batch file through its configuration as a terminal process`(): Unit = timeoutRunBlocking {
    val file = batchFixture.get()
    val started = CompletableDeferred<Triple<List<String>, String, String>>()
    interceptTerminalRuns(onProcess = { command, workingDirectory, title -> started.complete(Triple(command, workingDirectory, title)) }) { command, _, _ ->
      error("A batch file must not run as a shell command: $command")
    }

    performGutterAction(ShRunFileAction(), file)

    val (command, workingDirectory, title) = started.await()
    assertThat(command).containsExactly(cmdInterpreter(), CMD_OPTIONS, "call", file.virtualFile.toNioPath().toString())
    assertThat(workingDirectory).isEqualTo(file.virtualFile.parent.path)
    assertThat(title).isEqualTo("starter.bat")
  }

  @Test
  fun `a file of another language without a shebang gets no configuration`(): Unit = timeoutRunBlocking {
    assertThat(starter.prepare(textFixture.get())).isNull()
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
  }

  @Test
  fun `OK in the editor dialog adds a new configuration of a file as a saved configuration`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val title = interceptEditorDialog(ok = true)

    assertThat(starter.edit(script)).isTrue()

    assertThat(title.get()).isEqualTo("Create Run Configuration: 'starter.sh'")
    val settings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
    assertThat(settings.isTemporary).isFalse()
    assertThat((settings.configuration as ShRunConfiguration).scriptPath).isEqualTo(script.virtualFile.path)
    assertThat(runManager.selectedConfiguration).isSameAs(settings)
  }

  @Test
  fun `OK in the editor dialog saves the existing temporary configuration of a file`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(script)!!
    assertThat(settings.isTemporary).isTrue()
    val title = interceptEditorDialog(ok = true)

    assertThat(starter.edit(script)).isTrue()

    assertThat(title.get()).isEqualTo("Edit Run Configuration: '${settings.name}'")
    assertThat(settings.isTemporary).isFalse()
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).singleElement().isSameAs(settings)
  }

  @Test
  fun `Apply adds the new file configuration and keeps the editor dialog open`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    starter.setEditorDialog(disposable) { settings, _ ->
      val configurable = SingleConfigurationConfigurable.editSettings<RunConfiguration>(settings, null)
      val dialog = object : SingleConfigurableEditor(project, configurable, null, DialogWrapper.IdeModalityType.IDE) {
        fun applyChanges() {
          val action = getButtonMap().keys.single { it.getValue(Action.NAME) == CommonBundle.getApplyButtonText() }
          // The headless dialog cannot show a window, so invoke the action directly.
          action.actionPerformed(ActionEvent(this, ActionEvent.ACTION_PERFORMED, null))
        }
      }
      try {
        assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
        configurable.nameText = "Run starter script"

        dialog.applyChanges()

        assertThat(dialog.isDisposed).isFalse()
        assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
        assertThat(settings.name).isEqualTo("Run starter script")
      }
      finally {
        dialog.disposeIfNeeded()
      }
      false
    }

    assertThat(starter.edit(script)).isTrue()
  }

  @Test
  fun `Cancel after Apply keeps the new file configuration that Apply added`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    var applied: RunnerAndConfigurationSettings? = null
    starter.setEditorDialog(disposable) { settings, _ ->
      val configurable = SingleConfigurationConfigurable.editSettings<RunConfiguration>(settings, null)
      val dialog = object : SingleConfigurableEditor(project, configurable, null, DialogWrapper.IdeModalityType.IDE) {
        fun applyChanges() {
          val action = getButtonMap().keys.single { it.getValue(Action.NAME) == CommonBundle.getApplyButtonText() }
          // The headless dialog cannot show a window, so invoke the action directly.
          action.actionPerformed(ActionEvent(this, ActionEvent.ACTION_PERFORMED, null))
        }
      }
      try {
        configurable.nameText = "Run starter script"
        dialog.applyChanges()
        configurable.nameText = "Not applied"
        applied = settings
      }
      finally {
        dialog.disposeIfNeeded()
      }
      false
    }

    assertThat(starter.edit(scriptFixture.get())).isTrue()

    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(applied)
    assertThat(applied!!.name).isEqualTo("Run starter script")
  }

  @Test
  fun `Cancel in the editor dialog adds no configuration`(): Unit = timeoutRunBlocking {
    interceptEditorDialog(ok = false)

    assertThat(starter.edit(scriptFixture.get())).isTrue()

    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
  }

  @Test
  fun `Modify after a change of the shebang opens a new configuration, and Cancel keeps the old one`(): Unit = timeoutRunBlocking {
    val file = canceledEditFixture.get()
    val settings = starter.prepare(file)!!
    setText(file, "#!/bin/zsh -e\necho 1\n")
    val title = interceptEditorDialog(ok = false)

    assertThat(starter.edit(file)).isTrue()

    assertThat(title.get()).startsWith("Create Run Configuration: ")
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    val configuration = settings.configuration as ShRunConfiguration
    assertThat(configuration.interpreterPath).isEqualTo("/bin/bash")
    assertThat(configuration.interpreterOptions).isEmpty()
  }

  @Test
  fun `the editor dialog opens the existing configuration of a file`(): Unit = timeoutRunBlocking {
    val script = scriptFixture.get()
    val runManager = RunManager.getInstance(project)
    val settings = starter.prepare(script)!!
    withContext(Dispatchers.EDT) {
      runManager.makeStable(settings)
    }
    val title = interceptEditorDialog(ok = true)

    assertThat(starter.edit(script)).isTrue()

    assertThat(title.get()).isEqualTo("Edit Run Configuration: 'starter.sh'")
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
    assertThat(settings.isTemporary).isFalse()
  }

  @Test
  fun `the editor dialog fills in the script path, parent directory, and interpreter for a new configuration`(): Unit = timeoutRunBlocking {
    val file = eligibleScriptFixture.get()
    val (scriptPath, directory) = readAction { file.virtualFile.path to file.virtualFile.parent.path }
    val runManager = RunManager.getInstance(project)
    val dialogTitle = AtomicReference<String>()
    starter.setEditorDialog(disposable) { settings, title ->
      assertThat(runManager.hasSettings(settings)).isFalse()
      val configuration = settings.configuration as ShRunConfiguration
      assertThat(configuration.isExecuteScriptFile).isTrue()
      assertThat(configuration.scriptPath).isEqualTo(scriptPath)
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory)
      assertThat(configuration.interpreterPath).isEqualTo("/bin/bash")
      dialogTitle.set(title)
      false
    }

    assertThat(starter.edit(file)).isTrue()
    assertThat(dialogTitle.get()).isEqualTo("Create Run Configuration: 'eligible.sh'")
  }

  @Test
  fun `a file of another language without a shebang opens no editor dialog`(): Unit = timeoutRunBlocking {
    assertThat(starter.edit(textFixture.get())).isFalse()
  }

  @Test
  fun `OK in the editor dialog adds a new command configuration as a saved configuration`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val title = interceptEditorDialog(ok = true)

    starter.editCommand("echo test", directory, "README.md: bash", "bash")

    assertThat(title.get()).isEqualTo("Create Run Configuration: 'README.md: bash'")
    val settings = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).single()
    assertThat(settings.isTemporary).isFalse()
    val configuration = settings.configuration as ShRunConfiguration
    assertThat(configuration.isMarkdownCodeBlock).isTrue()
    assertThat(configuration.scriptText).isEqualTo("echo test")
    assertThat(configuration.scriptTextShell).isEqualTo("bash")
    assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory)
    assertThat(runManager.selectedConfiguration).isSameAs(settings)
  }

  @Test
  fun `OK in the editor dialog saves the existing temporary configuration of a command`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val settings = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    assertThat(settings.isTemporary).isTrue()
    val title = interceptEditorDialog(ok = true)

    starter.editCommand("echo test", directory, "README.md: bash", "bash")

    assertThat(title.get()).isEqualTo("Edit Run Configuration: '${settings.name}'")
    assertThat(settings.isTemporary).isFalse()
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).singleElement().isSameAs(settings)
  }

  @Test
  fun `the editor dialog opens the configuration of an earlier run of a command`(): Unit = timeoutRunBlocking {
    val runManager = RunManager.getInstance(project)
    val directory = project.basePath!!
    val settings = starter.prepareCommand("echo test", directory, "README.md: bash", "bash")
    val title = interceptEditorDialog(ok = false)

    starter.editCommand("echo test", directory, "README.md: bash", "bash")

    assertThat(title.get()).isEqualTo("Edit Run Configuration: '${settings.name}'")
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactly(settings)
  }

  private suspend fun assertGutterCreatesMatchingConfiguration(file: PsiFile, previous: RunnerAndConfigurationSettings) {
    val (path, directory) = readAction { file.virtualFile.path to file.virtualFile.parent.path }
    val runManager = RunManager.getInstance(project)
    val existing = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance()).toList()
    val editorSettings = Channel<RunnerAndConfigurationSettings>(Channel.UNLIMITED)
    starter.setEditorDialog(disposable) { settings, _ ->
      check(editorSettings.trySend(settings).isSuccess)
      false
    }

    val modify = ShModifyRunConfigurationAction()
    performGutterAction(modify, file)
    val proposed = editorSettings.receive()
    val proposedConfiguration = proposed.configuration as ShRunConfiguration
    assertThat(proposed).isNotSameAs(previous)
    assertThat(proposedConfiguration.isExecuteScriptFile).isTrue()
    assertThat(proposedConfiguration.scriptPath).isEqualTo(path)
    assertThat(proposedConfiguration.scriptWorkingDirectory).isEqualTo(directory)
    assertThat(runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())).containsExactlyElementsOf(existing)

    val terminalRun = CompletableDeferred<Pair<String, String>>()
    interceptTerminalRuns { _, workingDirectory, title ->
      terminalRun.complete(title to workingDirectory)
    }
    performGutterAction(ShRunFileAction(), file)
    val (title, workingDirectory) = terminalRun.await()
    val current = runManager.getConfigurationSettingsList(ShConfigurationType.getInstance())
    val replacement = current.single { it !in existing }
    val configuration = replacement.configuration as ShRunConfiguration
    assertThat(replacement).isNotSameAs(previous)
    assertThat(replacement.isTemporary).isTrue()
    assertThat(configuration.isExecuteScriptFile).isTrue()
    assertThat(configuration.scriptPath).isEqualTo(path)
    assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory)
    assertThat(workingDirectory).isEqualTo(directory)
    assertThat(title).isEqualTo(replacement.name)
    assertThat(current).containsExactlyInAnyOrderElementsOf(existing + replacement)

    performGutterAction(modify, file)
    assertThat(editorSettings.receive()).isSameAs(replacement)
  }

  private suspend fun performGutterAction(action: AnAction, file: PsiFile) {
    val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.PSI_FILE, file).build()
    withContext(Dispatchers.EDT) {
      action.actionPerformed(TestActionEvent.createTestEvent(action, context))
    }
  }

  /**
   * Gives the default shell an executable file, so the check of a configuration passes, and the configuration runs.
   * The test intercepts each run, so the file never starts.
   */
  private fun setExecutableDefaultShell(): String {
    val shell = Files.createFile(shellDirectory.resolve("bash"))
    shell.toFile().setExecutable(true)
    defaultShell.shell = shell.toString()
    return shell.toString()
  }

  /** Replaces the terminal. A shell or shebang run must not start a terminal process, so [onProcess] fails by default. */
  private fun interceptTerminalRuns(
    onProcess: (command: List<String>, workingDirectory: String, title: String) -> Unit = { command, _, _ ->
      error("Unexpected terminal process $command")
    },
    onRun: (command: String, workingDirectory: String, title: String) -> Unit,
  ) {
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(ShRunner::class.java, object : ShRunner {
      override fun isAvailable(project: Project): Boolean = true

      override fun run(project: Project, command: String, workingDirectory: String, title: String, activateToolWindow: Boolean) {
        onRun(command, workingDirectory, title)
      }

      override fun runProcess(
        project: Project,
        executable: String,
        arguments: List<String>,
        environment: Map<String, String>,
        workingDirectory: String,
        title: String,
        activateToolWindow: Boolean,
      ): Boolean {
        onProcess(listOf(executable) + arguments, workingDirectory, title)
        return true
      }
    }, disposable)
  }

  private suspend fun assertIneligible(file: PsiFile) {
    val dialogTitle = interceptEditorDialog(ok = false)
    assertThat(readAction { starter.canConfigure(file) }).isFalse()
    assertThat(starter.prepare(file)).isNull()
    assertThat(starter.edit(file)).isFalse()
    assertThat(dialogTitle.get()).isNull()
    assertThat(RunManager.getInstance(project).getConfigurationSettingsList(ShConfigurationType.getInstance())).isEmpty()
  }

  /** Answers each editor dialog with [ok] and gives the title of the last dialog. */
  private fun interceptEditorDialog(ok: Boolean): AtomicReference<String> {
    val title = AtomicReference<String>()
    starter.setEditorDialog(disposable) { _, dialogTitle ->
      title.set(dialogTitle)
      ok
    }
    return title
  }

  private suspend fun setText(file: PsiFile, text: String) {
    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(project) {
        val document = file.viewProvider.document!!
        document.setText(text)
        PsiDocumentManager.getInstance(project).commitDocument(document)
      }
    }
  }
}

private class PlainTextAndShellViewProvider(manager: PsiManager, file: VirtualFile, eventSystemEnabled: Boolean) :
  MultiplePsiFilesPerDocumentFileViewProvider(manager, file, eventSystemEnabled) {
  override fun getBaseLanguage(): Language = PlainTextLanguage.INSTANCE

  override fun getLanguages(): Set<Language> = setOf(PlainTextLanguage.INSTANCE, ShLanguage.INSTANCE)

  override fun createFile(lang: Language): PsiFile? = when (lang) {
    PlainTextLanguage.INSTANCE -> PsiPlainTextFileImpl(this)
    ShLanguage.INSTANCE -> ShFile(this)
    else -> null
  }

  override fun cloneInner(fileCopy: VirtualFile): MultiplePsiFilesPerDocumentFileViewProvider =
    PlainTextAndShellViewProvider(manager, fileCopy, false)
}

/** A fake Linux environment, such as the environment of a WSL project. */
private val LINUX = object : EelDescriptor {
  override val name: String = "linux"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}
