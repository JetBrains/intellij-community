// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.plugins.markdown.extensions

// @spec plugins/sh/spec/markdown-code-block-run-configuration.spec.md
// @spec plugins/sh/spec/markdown-code-block-line-run-configuration.spec.md

import com.intellij.codeInsight.daemon.impl.LineMarkersPass.getDisplayedLineMarkers
import com.intellij.icons.AllIcons
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.actions.runAnything.activity.CommandRunAnythingProvider
import com.intellij.ide.actions.runAnything.activity.RunAnythingProvider
import com.intellij.ide.actions.runAnything.activity.RunAnythingProviderBase
import com.intellij.lang.Language
import com.intellij.markdown.jcef.preview.HtmlSourceTextPreprocessor
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.rpc.lite.LiteRemoteApiProviderService
import com.intellij.platform.rpc.lite.RemoteApiProvider
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.util.concurrency.annotations.RequiresEdt
import fleet.rpc.RemoteApi
import fleet.rpc.RemoteApiDescriptor
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.CommandRunnerExtension
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCodeFenceRunner
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownCommandWorkingDirectoryPaths
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.MarkdownRunnerContext
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.PreviewCommandRunnability
import org.intellij.plugins.markdown.extensions.jcef.commandRunner.getMarkdownCommandWorkingDirectoryPaths
import org.intellij.plugins.markdown.injection.aliases.CodeFenceLanguageGuesser
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.intellij.plugins.markdown.ui.preview.BrowserPipe
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanel
import org.intellij.plugins.markdown.ui.preview.PreviewClickConfirmation
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Point
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

@TestApplication
class MarkdownCommandRunnerLineMarkersTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private val markdownRunnerEp = MarkdownCodeFenceRunner.EP_NAME
  private val capturingRunner = CapturingRunner()
  private lateinit var runnerDisposable: Disposable
  private lateinit var registeredRunners: List<MarkdownCodeFenceRunner>

  @BeforeEach
  fun setUp() {
    registeredRunners = markdownRunnerEp.extensionList
    runnerDisposable = Disposer.newDisposable()
    Disposer.register(disposable, runnerDisposable)
    ExtensionTestUtil.maskExtensions(markdownRunnerEp, listOf(capturingRunner), runnerDisposable)
    val testMdFile = myFixture.addFileToProject("foo/test.md", "```bash\npwd\n```")
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        myFixture.openFileInEditor(testMdFile.virtualFile)
      }
    }
  }

  @AfterEach
  fun tearDown() {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = null
  }

  @Test
  fun `block run marker is shown for shell code fence`() {
    myFixture.doHighlighting()
    val markers = timeoutRunBlocking { readAction { getDisplayedLineMarkers(myFixture.editor.document, myFixture.project) } }
    assertNotNull(markers.firstOrNull { it.icon == AllIcons.RunConfigurations.TestState.Run_run })
  }

  @Test
  fun `line run marker includes continued lines`(): Unit = timeoutRunBlocking {
    ExtensionTestUtil.maskExtensions(RunAnythingProvider.EP_NAME, listOf(object : RunAnythingProviderBase<String>() {
      override fun findMatchingValue(dataContext: DataContext, pattern: String): String? = pattern.takeIf { it.startsWith("npm start ") }
      override fun getCommand(value: String): String = value
      override fun execute(dataContext: DataContext, value: String) = Unit
    }), disposable)
    val file = myFixture.addFileToProject("foo/README.md", """
      ```
      npm start -- \
      --port=9090 \
      --host=example.com
      npm stop
      ```
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(file.virtualFile)

      withContext(Dispatchers.Default) { myFixture.doHighlighting() }

      val marker = getDisplayedLineMarkers(myFixture.editor.document, myFixture.project).single { it.icon == AllIcons.RunConfigurations.TestState.Run }
      assertEquals(1, myFixture.editor.document.getLineNumber(marker.startOffset))
      assertEquals("Run 'npm start -- --port=9090 --host=example.com'", marker.lineMarkerTooltip)
    }
  }

  @Test
  fun `line run marker recognizes asdf command`(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("foo/asdf.md", "Run `asdf install nodejs 18.16.0`")
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(file.virtualFile)
      withContext(Dispatchers.Default) { myFixture.doHighlighting() }

      val markers = getDisplayedLineMarkers(myFixture.editor.document, myFixture.project)
      assertNotNull(markers.firstOrNull { it.icon == AllIcons.RunConfigurations.TestState.Run })
    }
  }

  @Test
  fun `run context shortcut executes a shell code fence`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    withContext(Dispatchers.EDT) {
      val editor = myFixture.editor
      editor.caretModel.moveToOffset(editor.document.text.indexOf("pwd"))
      val shortcut = KeymapUtil.getPrimaryShortcut("RunClass") as KeyboardShortcut
      val stroke = shortcut.firstKeyStroke
      val inputEvent = KeyEvent(
        editor.contentComponent, KeyEvent.KEY_PRESSED, 0, stroke.modifiers, stroke.keyCode, KeyEvent.CHAR_UNDEFINED,
      )

      assertTrue(EditorTestFixture.performEditorShortcut(editor, myFixture.project, shortcut, inputEvent, "run shortcut"))
      awaitRunner()
      assertEquals("pwd", capturingRunner.capturedCommand?.trim())
    }
  }

  /**
   * The trust check runs in a coroutine, so the runner returns before the dialog. The test waits for the dialog.
   * A run after the refusal would fail the test, because the test project has no Terminal tool window.
   */
  @Test
  fun `a shell block in an untrusted project asks for trust before the run, and a refusal keeps the project untrusted`(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val shellLanguage = CodeFenceLanguageGuesser.guessLanguageForExecution("bash")
    val shellRunner = registeredRunners.first { it.isApplicable(shellLanguage) }
    val project = myFixture.project
    val file = myFixture.file.virtualFile
    val directory = file.parent.path
    val context = MarkdownRunnerContext(
      sourceFileUrl = file.url,
      showTargetChooser = false,
      component = JPanel(),
      x = 0,
      y = 0,
      workingDirectoryPaths = MarkdownCommandWorkingDirectoryPaths(directory, directory, "/foo"),
      fenceLanguage = "bash",
    )
    val dialogMessage = CompletableDeferred<String>()
    val trustCheck = Disposer.newDisposable(disposable, "trust check")
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(trustCheck)
    val previousDialog = TestDialogManager.setTestDialog(TestDialog { message ->
      dialogMessage.complete(message)
      Messages.NO
    })
    TrustedProjects.setProjectTrusted(project, false)
    try {
      withContext(Dispatchers.EDT) { shellRunner.run("pwd", project, context) }

      assertEquals(MarkdownBundle.message("markdown.untrusted.project.dialog.text"), dialogMessage.await())
      withContext(Dispatchers.EDT) {}
      assertFalse(TrustedProjects.isProjectTrusted(project))
    }
    finally {
      TrustedProjects.setProjectTrusted(project, true)
      Disposer.dispose(trustCheck)
      TestDialogManager.setTestDialog(previousDialog)
    }
  }

  /**
   * The test runtime has no backend API of the Shell Script configurations, so each request of the runner ends in a warning.
   * The runner sends its requests in order. So when the request of the trusted call fails, a request of the refused call would have failed before it.
   */
  @Test
  fun `Modify Run Configuration of a shell block in an untrusted project asks for trust, and a refusal sends no request`(): Unit = timeoutRunBlocking(timeout = 60.seconds) {
    val shellLanguage = CodeFenceLanguageGuesser.guessLanguageForExecution("bash")
    val shellRunner = registeredRunners.first { it.isApplicable(shellLanguage) }
    val project = myFixture.project
    val file = myFixture.file.virtualFile
    val directory = file.parent.path
    val context = MarkdownRunnerContext(
      sourceFileUrl = file.url,
      showTargetChooser = false,
      component = JPanel(),
      x = 0,
      y = 0,
      workingDirectoryPaths = MarkdownCommandWorkingDirectoryPaths(directory, directory, "/foo"),
      fenceLanguage = "bash",
    )
    val failedRequests = AtomicInteger()
    val trustedRequestFailed = CompletableDeferred<Unit>()
    val token = LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
      override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
        if (message.startsWith("Cannot add or edit the run configuration of a Markdown code block")) {
          failedRequests.incrementAndGet()
          trustedRequestFailed.complete(Unit)
        }
        return true
      }
    })
    val dialogMessage = CompletableDeferred<String>()
    val trustCheck = Disposer.newDisposable(disposable, "trust check")
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(trustCheck)
    val previousDialog = TestDialogManager.setTestDialog(TestDialog { message ->
      dialogMessage.complete(message)
      Messages.NO
    })
    TrustedProjects.setProjectTrusted(project, false)
    try {
      withContext(Dispatchers.EDT) { shellRunner.modifyRunConfiguration("pwd", project, context) }

      assertEquals(MarkdownBundle.message("markdown.untrusted.project.dialog.text"), dialogMessage.await())
      withContext(Dispatchers.EDT) {}
      assertFalse(TrustedProjects.isProjectTrusted(project))

      TrustedProjects.setProjectTrusted(project, true)
      withContext(Dispatchers.EDT) { shellRunner.modifyRunConfiguration("pwd", project, context) }
      trustedRequestFailed.await()
      assertEquals(1, failedRequests.get())
    }
    finally {
      token.finish()
      TrustedProjects.setProjectTrusted(project, true)
      Disposer.dispose(trustCheck)
      TestDialogManager.setTestDialog(previousDialog)
    }
  }

  @Test
  fun `a Markdown configuration name includes the file name and fence language`() =
    checkConfigurationName("README.md", "bash", "README.md: bash")

  @Test
  fun `a Markdown configuration name uses the first word of the info string as written`() =
    checkConfigurationName("README.md", "Bash title=build", "README.md: Bash")

  @Test
  fun `a Markdown configuration name uses only the file name without a fence language`() =
    checkConfigurationName("README.md", null, "README.md")

  @Test
  fun `a Markdown configuration name omits parent directories`() =
    checkConfigurationName("docs/build/README.md", "bash", "README.md: bash")

  private fun checkConfigurationName(filePath: String, fenceLanguage: String?, expectedName: String): Unit = timeoutRunBlocking {
    val requestedName = CompletableDeferred<String>()
    val provider = object : RemoteApiProvider {
      override suspend fun <T : RemoteApi<Unit>> resolve(descriptor: RemoteApiDescriptor<T>): T = tryResolve(descriptor)

      override fun <T : RemoteApi<Unit>> tryResolve(descriptor: RemoteApiDescriptor<T>): T = descriptor.clientStub { method, arguments ->
        when (method) {
          "isProjectTrusted" -> true
          "editCommand" -> {
            requestedName.complete(arguments[3] as String)
            Unit
          }
          else -> error("Unexpected remote API call: $method")
        }
      }
    }
    ExtensionTestUtil.maskExtensions(RemoteApiProvider.EP_NAME, listOf(provider), disposable, fireEvents = false)
    ApplicationManager.getApplication().replaceService(
      LiteRemoteApiProviderService::class.java, LiteRemoteApiProviderService(this), disposable,
    )
    val shellRunner = registeredRunners.single { it.javaClass.simpleName == "ShMarkdownRunner" }
    val project = myFixture.project
    val directory = requireNotNull(project.basePath)
    withContext(Dispatchers.EDT) {
      val context = MarkdownRunnerContext(
        sourceFileUrl = "file:///$filePath",
        showTargetChooser = false,
        component = JPanel(),
        x = 0,
        y = 0,
        workingDirectoryPaths = MarkdownCommandWorkingDirectoryPaths(directory, directory, ""),
        fenceLanguage = fenceLanguage,
      )
      shellRunner.modifyRunConfiguration("pwd", project, context)
    }

    assertEquals(expectedName, requestedName.await())
  }

  @Test
  fun `terminal fence markers use the frontend runner`(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    Disposer.dispose(runnerDisposable)
    ExtensionTestUtil.maskExtensions(markdownRunnerEp, registeredRunners, disposable)

    val titles = mapOf(
      "shell" to "Run Shell Snippet",
      "bash" to "Run Bash Snippet",
      "sh" to "Run Sh Snippet",
      "zsh" to "Run Zsh Snippet",
      "console" to "Run Console Snippet",
      "powershell" to "Run PowerShell Snippet",
      "posh" to "Run PowerShell Snippet",
      "pwsh" to "Run PowerShell Snippet",
      "PowerShell" to "Run PowerShell Snippet",
    )
    for ((alias, title) in titles) {
      val file = myFixture.addFileToProject("foo/$alias.md", "```$alias\npwd\n```")
      withContext(Dispatchers.EDT) { myFixture.openFileInEditor(file.virtualFile) }
      myFixture.doHighlighting()
      withContext(Dispatchers.EDT) {
        val markers = getDisplayedLineMarkers(myFixture.editor.document, myFixture.project)
        val marker = markers.firstOrNull { it.icon == AllIcons.RunConfigurations.TestState.Run_run }
        assertNotNull(marker, "The $alias fence must have a block marker")
        val renderer = marker!!.createGutterRenderer() as GutterIconRenderer
        val action = renderer.popupMenuActions!!.getChildren(null).first()
        assertEquals(title, action.templatePresentation.text, "The run action of the $alias fence")
      }
    }
  }

  @Test
  fun `preview preserves distinct Bash and Zsh fence languages`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val pipe = TestBrowserPipe()
    val extension = createPreviewExtension(pipe)
    val command = "ls \"$(pwd)\""
    val bashHtml = extension.processCodeBlock(command, "bash")
    val zshHtml = extension.processCodeBlock(command, "zsh")
    assertFalse(bashHtml == zshHtml)

    withContext(Dispatchers.EDT) {
      for (shell in listOf("bash", "zsh")) {
        capturingRunner.capturedCommand = null
        clickPreviewBlock(pipe, if (shell == "bash") bashHtml else zshHtml)
        awaitRunner()

        assertEquals(command, capturingRunner.capturedCommand)
        assertEquals(shell, capturingRunner.capturedContext?.fenceLanguage)
      }
    }
  }

  @Test
  fun `block run marker preserves a blank line in a quoted argument`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val command = "echo \"a\n\nb\""
    withContext(Dispatchers.EDT) {
      myFixture.configureByText("README.md", "```bash\n$command\n```")

      fireBlockMarkerAction()
    }

    assertEquals(command, capturingRunner.capturedCommand)
  }

  @Test
  fun `block marker runs only the prompt lines of a console block`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val file = myFixture.addFileToProject("foo/console.md", "```console\n$ echo one\none\n# whoami\nroot\n```")
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(file.virtualFile)

      fireBlockMarkerAction()

      assertEquals(" echo one\n whoami", capturingRunner.capturedCommand)
    }
  }

  @Test
  fun `preview runs only the prompt lines of a console block`(): Unit = timeoutRunBlocking {
    replacePreviewCommandRunnability("")
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val pipe = TestBrowserPipe()
    val extension = createPreviewExtension(pipe)
    val content = "$ echo one\none"
    val consoleHtml = extension.processCodeBlock(content, "console")
    val shellHtml = extension.processCodeBlock(content, "shell")

    withContext(Dispatchers.EDT) {
      clickPreviewBlock(pipe, consoleHtml)
      PlatformTestUtil.waitWithEventsDispatching("The console command did not execute", { capturingRunner.capturedCommand != null }, 10)

      assertEquals(" echo one", capturingRunner.capturedCommand)
      capturingRunner.capturedCommand = null

      clickPreviewBlock(pipe, shellHtml)
      PlatformTestUtil.waitWithEventsDispatching("The shell command did not execute", { capturingRunner.capturedCommand != null }, 10)

      assertEquals(" echo one\none", capturingRunner.capturedCommand)
    }
  }

  @Test
  fun `PowerShell block reaches the frontend intact without the language plugin`(): Unit = timeoutRunBlocking {
    assertNull(Language.findLanguageByID("PowerShell"))
    capturingRunner.acceptsLanguage = registeredRunners.single { it.javaClass.simpleName == "ShMarkdownRunner" }::isApplicable
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val command = "\$text = @'\n# text\n\n'@\n\$env:EXAMPLE = \$text"
    val file = myFixture.addFileToProject("foo/powershell.md", "```powershell title=demo\n$command\n```")
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(file.virtualFile)

      fireBlockMarkerAction()

      assertEquals(command, capturingRunner.capturedCommand?.trim())
    }
  }

  @Test
  fun `preview preserves PowerShell commands and strips shell comments`(): Unit = timeoutRunBlocking {
    capturingRunner.acceptsLanguage = registeredRunners.single { it.javaClass.simpleName == "ShMarkdownRunner" }::isApplicable
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val pipe = TestBrowserPipe()
    val extension = createPreviewExtension(pipe)
    val command = "\$value = 'hello' # comment"
    val shellHtml = extension.processCodeBlock(command, "shell")
    val powerShellHtml = extension.processCodeBlock(command, "powershell")
    assertFalse(shellHtml == powerShellHtml)

    withContext(Dispatchers.EDT) {
      clickPreviewBlock(pipe, powerShellHtml)
      PlatformTestUtil.waitWithEventsDispatching("The PowerShell runner did not execute", { capturingRunner.capturedCommand != null }, 10)

      assertEquals(command, capturingRunner.capturedCommand)
      capturingRunner.capturedCommand = null

      clickPreviewBlock(pipe, shellHtml)
      PlatformTestUtil.waitWithEventsDispatching("The shell command did not execute", { capturingRunner.capturedCommand != null }, 10)

      assertEquals("\$value = 'hello'", capturingRunner.capturedCommand)
    }
  }

  @Test
  fun `preview line icon of a fence runs after the second render`() {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val command = "echo second-render-${System.nanoTime()}"
    val runnability = replacePreviewCommandRunnability(command)
    val file = myFixture.addFileToProject("foo/second-render.md", "```shell\n$command\n```").virtualFile
    val pipe = TestBrowserPipe()
    createRegisteredPreviewExtension(createPreviewPanel(file, pipe))

    renderPreview(file)
    val html = renderPreview(file)

    clickPreviewLine(pipe, html)
    assertEquals(command, runnability.executedCommand?.trim())
  }

  @Test
  fun `preview puts the run-line icon of a fence before the text of its line`() {
    val command = "echo plain-${System.nanoTime()}"
    replacePreviewCommandRunnability(command)
    val file = myFixture.addFileToProject("foo/plain.md", "```shell\necho first\n$command\n```").virtualFile
    createRegisteredPreviewExtension(createPreviewPanel(file, TestBrowserPipe()))

    val html = renderPreview(file)

    val lineIcon = html.indexOf("class='run-icon-line code-block'")
    assertTrue(lineIcon >= 0, "The command has no colored token, but it must still get a run-line icon: $html")
    assertTrue(lineIcon < html.indexOf(command), "The run-line icon must come before the text of its line: $html")
    assertTrue(lineIcon > html.indexOf("echo first"), "The run-line icon must come after the previous line: $html")
  }

  @Test
  fun `preview gives the first line of a fence a run-line icon also when the fence has a block icon`() {
    val command = "echo first-${System.nanoTime()}"
    replacePreviewCommandRunnability(command)
    val file = myFixture.addFileToProject("foo/first-line.md", "```shell\n$command\necho second\n```").virtualFile
    createRegisteredPreviewExtension(createPreviewPanel(file, TestBrowserPipe()))

    val html = renderPreview(file)

    val blockIcon = html.indexOf("class='run-icon code-block'")
    val lineIcon = html.indexOf("class='run-icon-line code-block'")
    assertTrue(blockIcon >= 0, "The fence must have a block icon: $html")
    assertTrue(lineIcon >= 0, "The first line must have a run-line icon: $html")
    assertTrue(blockIcon < lineIcon, "The block icon comes first, for the outer column: $html")
    assertTrue(lineIcon < html.indexOf(command, lineIcon), "The run-line icon must come before the text of its line: $html")
  }

  @Test
  fun `preview gives the first line of a fence a run-line icon when the fence has no block icon`() {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    capturingRunner.acceptsLanguage = registeredRunners.single { it.javaClass.simpleName == "ShMarkdownRunner" }::isApplicable
    val command = "echo no-block-${System.nanoTime()}"
    val runnability = replacePreviewCommandRunnability(command)
    val file = myFixture.addFileToProject("foo/no-block.md", "```text\n$command\n```").virtualFile
    val pipe = TestBrowserPipe()
    createRegisteredPreviewExtension(createPreviewPanel(file, pipe))

    val html = renderPreview(file)

    assertFalse(html.contains("class='run-icon code-block'"), "No block runner handles a text fence: $html")
    clickPreviewLine(pipe, html)
    assertEquals(command, runnability.executedCommand?.trim())
  }

  @ParameterizedTest
  @ValueSource(strings = [
    "```\necho \"GreenKIntro\"\n```",
    "`echo \"GreenKIntro\"`",
    "```\necho a && echo \"<b>\"\n```",
    "```\necho \"&quot;\"\n```",
    "`echo \"&quot;\"`",
  ])
  fun `preview run button preserves shell commands`(markdown: String): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val executedCommand = CompletableDeferred<String>()
    val provider = object : CommandRunAnythingProvider("echo") {
      override fun execute(dataContext: DataContext, value: String) {
        executedCommand.complete(value)
      }
    }
    ExtensionTestUtil.maskExtensions(RunAnythingProvider.EP_NAME, listOf(provider), disposable)
    val file = myFixture.addFileToProject("foo/quoted-command.md", markdown).virtualFile
    val pipe = TestBrowserPipe()
    createRegisteredPreviewExtension(createPreviewPanel(file, pipe))
    val html = renderPreview(file)

    withContext(Dispatchers.EDT) {
      clickPreviewLine(pipe, html)
    }

    assertEquals(markdown.trim('`', '\n'), executedCommand.await())
  }

  @Test
  fun `preview block icon runs after the preview extensions reload`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val command = "echo reload-${System.nanoTime()}"
    replacePreviewCommandRunnability(command)
    val file = myFixture.addFileToProject("foo/reload.md", "```shell\n$command\n```").virtualFile
    val panel = createPreviewPanel(file, TestBrowserPipe())
    val extension = createRegisteredPreviewExtension(panel)
    val html = renderPreview(file)

    withContext(Dispatchers.EDT) {
      Disposer.dispose(extension)
      createRegisteredPreviewExtension(panel)

      clickPreviewBlock(panel.browserPipe as TestBrowserPipe, html)
      PlatformTestUtil.waitWithEventsDispatching("The block runner did not execute", { capturingRunner.capturedCommand != null }, 10)
      assertEquals(command, capturingRunner.capturedCommand?.trim())
    }
  }

  @Test
  fun `unsupported fences have no block marker without a runner`(): Unit = timeoutRunBlocking {
    Disposer.dispose(runnerDisposable)
    ExtensionTestUtil.maskExtensions(markdownRunnerEp, emptyList(), disposable)

    withContext(Dispatchers.EDT) {
      for (language in listOf("markdown", "unknown-test-language")) {
        val file = myFixture.addFileToProject("foo/$language.md", "```$language\ntext\n```")
        myFixture.openFileInEditor(file.virtualFile)
        withContext(Dispatchers.Default) { myFixture.doHighlighting() }
        val markers = getDisplayedLineMarkers(myFixture.editor.document, myFixture.project)
        assertNull(markers.firstOrNull { it.icon == AllIcons.RunConfigurations.TestState.Run_run })
      }
    }
  }

  @Test
  fun `block run marker invokes runner with base directory as working directory`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = false
    withContext(Dispatchers.EDT) {
      fireBlockMarkerAction()
      val expected = BaseProjectDirectories.getInstance(myFixture.project).getBaseDirectoryFor(myFixture.file.virtualFile)?.canonicalPath
      assertEquals(expected, capturingRunner.capturedDir)
    }
  }

  @Test
  fun `block run marker invokes runner with file directory as working directory when setting is enabled`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    withContext(Dispatchers.EDT) {
      fireBlockMarkerAction()
      assertEquals(myFixture.file.virtualFile.parent.canonicalPath, capturingRunner.capturedDir)
    }
  }

  @Test
  fun `frontend uses the project directory for a file without a parent`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      checkDirectoryForParentlessFile(useFileDirectory = false)
    }
  }

  @Test
  fun `frontend uses the file directory for a file without a parent`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      checkDirectoryForParentlessFile(useFileDirectory = true)
    }
  }

  @RequiresEdt
  private fun checkDirectoryForParentlessFile(useFileDirectory: Boolean) {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = useFileDirectory
    val backendFile = myFixture.file.virtualFile
    val frontendFile = object : LightVirtualFile("remote.md", myFixture.file.text) {
      override fun getPath(): String = backendFile.path
    }
    assertNull(frontendFile.parent)
    val paths = requireNotNull(getMarkdownCommandWorkingDirectoryPaths(myFixture.project, frontendFile))
    val sourcePaths = requireNotNull(getMarkdownCommandWorkingDirectoryPaths(myFixture.project, backendFile))
    assertEquals(sourcePaths.projectDirectory, paths.projectDirectory)
    assertEquals(sourcePaths.fileDirectory, paths.fileDirectory)
    assertFalse(paths.fileDirectory == paths.projectDirectory)

    capturingRunner.run(
      "pwd", myFixture.project,
      MarkdownRunnerContext(frontendFile.url, false, myFixture.editor.contentComponent, 0, 0, paths),
    )

    assertEquals(if (useFileDirectory) sourcePaths.fileDirectory else sourcePaths.projectDirectory, capturingRunner.capturedDir)
  }

  @Test
  fun `block run marker passes the Markdown source file to the runner`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true

    withContext(Dispatchers.EDT) {
      fireBlockMarkerAction()

      assertEquals(myFixture.file.virtualFile.url, capturingRunner.capturedContext?.sourceFileUrl)
      assertEquals("bash", capturingRunner.capturedContext?.fenceLanguage)
    }
  }

  @Test
  fun `gutter popup action requests the target chooser`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true

    withContext(Dispatchers.EDT) {
      fireBlockMarkerAction(place = ActionPlaces.EDITOR_GUTTER_POPUP)

      assertTrue(capturingRunner.capturedContext?.showTargetChooser == true)
    }
  }

  @Test
  fun `frontend runs an existing target without choosing a working directory`(): Unit = timeoutRunBlocking {
    capturingRunner.reuseTarget = true

    withContext(Dispatchers.EDT) {
      fireBlockMarkerAction(place = ActionPlaces.EDITOR_GUTTER_POPUP)

      assertNull(capturingRunner.capturedDir)
      assertNull(MarkdownSettings.getInstance().useFileDirectoryForCommands)
      assertTrue(capturingRunner.capturedContext?.showTargetChooser == true)
    }
  }

  @Test
  fun `keyboard gutter action anchors the chooser after scrolling`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val prefix = "\n".repeat(100)
    val file = myFixture.addFileToProject("foo/scrolled.md", prefix + "```shell\npwd\n```")
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(file.virtualFile)
      val editor = myFixture.editor as EditorEx
      EditorTestUtil.setEditorVisibleSize(editor, 80, 10)
      editor.scrollingModel.disableAnimation()
      editor.scrollingModel.scrollVertically(95 * editor.lineHeight)
      assertTrue(editor.scrollingModel.verticalScrollOffset > 0)

      fireBlockMarkerAction(place = ActionPlaces.EDITOR_GUTTER_POPUP, inputEvent = null)

      val context = requireNotNull(capturingRunner.capturedContext)
      val expectedPoint = SwingUtilities.convertPoint(
        editor.contentComponent, editor.logicalPositionToXY(LogicalPosition(100, 3)), editor.component,
      )
      val actualPoint = SwingUtilities.convertPoint(context.component, Point(context.x, context.y), editor.component)
      assertEquals(expectedPoint, actualPoint)
    }
  }

  @Test
  fun `gutter popup action anchors the chooser at the mouse click`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    withContext(Dispatchers.EDT) {
      val editor = myFixture.editor
      val clickPoint = Point(240, 80)
      val screenPoint = Point(clickPoint).also { SwingUtilities.convertPointToScreen(it, editor.component) }
      val inputEvent = MouseEvent(
        editor.component, MouseEvent.MOUSE_RELEASED, 0, 0, clickPoint.x, clickPoint.y,
        screenPoint.x, screenPoint.y, 1, false, MouseEvent.BUTTON1,
      )

      fireBlockMarkerAction(place = ActionPlaces.EDITOR_GUTTER_POPUP, inputEvent = inputEvent)

      val context = requireNotNull(capturingRunner.capturedContext)
      val actualPoint = SwingUtilities.convertPoint(context.component, Point(context.x, context.y), editor.component)
      assertEquals(clickPoint, actualPoint)
    }
  }

  @Test
  fun `frontend runner uses the action editor`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    withContext(Dispatchers.EDT) {
      val editorFactory = EditorFactory.getInstance()
      val actionEditor = editorFactory.createEditor(myFixture.editor.document, myFixture.project)
      try {
        fireBlockMarkerAction(editor = actionEditor)

        assertEquals("pwd", capturingRunner.capturedCommand?.trim())
        assertSame(actionEditor.contentComponent, capturingRunner.capturedContext?.component)
      }
      finally {
        editorFactory.releaseEditor(actionEditor)
      }
    }
  }

  @Test
  fun `gutter popup action tells the user that it opens the terminal chooser`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val action = getBlockGutterRenderer().clickAction!!
      val event = createGutterEvent(action, ActionPlaces.EDITOR_GUTTER_POPUP)

      action.update(event)

      assertEquals("Choose Terminal...", event.presentation.text)
    }
  }

  @ParameterizedTest
  @ValueSource(strings = [ActionPlaces.EDITOR_GUTTER, ActionPlaces.EDITOR_GUTTER_POPUP])
  fun `both gutter menus let the user modify the run configuration`(place: String): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    capturingRunner.runConfiguration = true
    withContext(Dispatchers.EDT) {
      val renderer = getBlockGutterRenderer()
      val group = renderer.clickAction as ActionGroup
      assertTrue(group.templatePresentation.isPerformGroup)
      assertFalse(group.templatePresentation.isPopupGroup)
      assertSame(group, renderer.popupMenuActions!!.getChildren(null).single())
      val popupActions = group.getChildren(null)
      val texts = popupActions.map { action ->
        val event = createGutterEvent(action, place, ActionUiKind.POPUP)
        action.update(event)
        event.presentation.text
      }
      val chooseTerminal = place == ActionPlaces.EDITOR_GUTTER_POPUP
      val runText = if (chooseTerminal) "Choose Terminal..." else "Test Runner"
      assertEquals(listOf(runText, "Modify Run Configuration\u2026"), texts)

      val modifyAction = popupActions[1]
      val modifyEvent = createGutterEvent(modifyAction, place, ActionUiKind.POPUP)
      ActionUtil.performAction(modifyAction, modifyEvent)
      PlatformTestUtil.waitWithEventsDispatching("The runner did not open the run configuration", { capturingRunner.modifiedCommand != null }, 10)
      assertEquals("pwd", capturingRunner.modifiedCommand?.trim())
      assertEquals(myFixture.file.virtualFile.url, capturingRunner.modifiedContext?.sourceFileUrl)
      assertNull(capturingRunner.capturedCommand)

      val runAction = popupActions[0]
      val runEvent = createGutterEvent(runAction, place, ActionUiKind.POPUP)
      ActionUtil.performAction(runAction, runEvent)
      awaitRunner()
      assertEquals(chooseTerminal, capturingRunner.capturedContext!!.showTargetChooser)
    }
  }

  @Test
  fun `block run marker strips trailing hash comment from command`(): Unit = timeoutRunBlocking {
    MarkdownSettings.getInstance().useFileDirectoryForCommands = true
    val testMdFile = myFixture.addFileToProject(
      "foo/withComment.md",
      "```bash\nnpm run dev       # start Vite dev server (HMR, localhost:5173)\n```"
    )
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(testMdFile.virtualFile)
      fireBlockMarkerAction()
      val command = capturingRunner.capturedCommand
      assertNotNull(command, "Runner was not invoked")
      assertEquals("npm run dev", command!!.trim())
    }
  }

  private fun createPreviewExtension(pipe: BrowserPipe? = null): CommandRunnerExtension {
    val panel = createPreviewPanel(myFixture.file.virtualFile, pipe)
    return CommandRunnerExtension(panel, CommandRunnerExtension.Provider()).also { Disposer.register(disposable, it) }
  }

  private fun createRegisteredPreviewExtension(panel: MarkdownHtmlPanel): CommandRunnerExtension {
    val provider = requireNotNull(MarkdownExtensionsUtil.findBrowserExtensionProvider<CommandRunnerExtension.Provider>())
    val extension = provider.createBrowserExtension(panel) as CommandRunnerExtension
    Disposer.register(disposable, extension)
    return extension
  }

  private fun renderPreview(file: VirtualFile): String {
    return runReadAction {
      val document = requireNotNull(FileDocumentManager.getInstance().getDocument(file))
      HtmlSourceTextPreprocessor().preprocessText(myFixture.project, document, file)
    }
  }

  private fun replacePreviewCommandRunnability(runnableCommand: String): RecordingPreviewCommandRunnability {
    val runnability = RecordingPreviewCommandRunnability(runnableCommand)
    ApplicationManager.getApplication().replaceService(PreviewCommandRunnability::class.java, runnability, disposable)
    return runnability
  }

  private fun createPreviewPanel(virtualFile: VirtualFile, pipe: BrowserPipe?): MarkdownHtmlPanel {
    val component = myFixture.editor.component
    val project = myFixture.project
    val panel = object : MarkdownHtmlPanel {
      override fun getComponent(): JComponent = component
      override fun getProject(): Project = project
      override fun getVirtualFile(): VirtualFile = virtualFile
      override fun getBrowserPipe(): BrowserPipe? = pipe
      override fun setHtml(html: String, initialScrollOffset: Int, document: VirtualFile?) = Unit
      override fun reloadWithOffset(offset: Int) = Unit
      override fun addScrollListener(listener: MarkdownHtmlPanel.ScrollListener) = Unit
      override fun removeScrollListener(listener: MarkdownHtmlPanel.ScrollListener) = Unit
      override fun dispose() = Unit
    }
    Disposer.register(disposable, panel)
    return panel
  }

  private fun clickPreviewBlock(pipe: TestBrowserPipe, html: String) {
    val command = requireNotNull(Regex("data-command='([^']+)'").find(html)).groupValues[1]
    pipe.receive("runBlock", "$command::0:0:0")
  }

  private fun clickPreviewLine(pipe: TestBrowserPipe, html: String) {
    val command = requireNotNull(Regex("class='run-icon-line[^']*'[^>]*data-command='([^']+)'").find(html)) {
      "The preview has no run-line icon: $html"
    }.groupValues[1]
    pipe.receive("runLine", "$command:0:0:${PreviewClickConfirmation.GENUINE_CLICK}")
  }

  private class RecordingPreviewCommandRunnability(private val runnableCommand: String) : PreviewCommandRunnability {
    var executedCommand: String? = null

    override fun isRunnable(project: Project, file: VirtualFile?, command: String, allowRunConfigurations: Boolean): Boolean {
      return command == runnableCommand
    }

    override fun execute(project: Project, file: VirtualFile?, command: String, executorId: String, workingDirectory: String) {
      executedCommand = command
    }

    override suspend fun resolvePending(): Boolean = false
  }

  @RequiresEdt
  private suspend fun fireBlockMarkerAction(
    place: String = ActionPlaces.EDITOR_GUTTER,
    editor: Editor = myFixture.editor,
    inputEvent: MouseEvent? = MouseEvent(editor.component, MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, 1, false),
  ) {
    val action = getBlockGutterRenderer().clickAction!!
    val event = createGutterEvent(action, place, editor = editor, inputEvent = inputEvent)
    ActionUtil.performAction(action, event)
    awaitRunner()
  }

  @RequiresEdt
  private suspend fun getBlockGutterRenderer(): GutterIconRenderer {
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    val markers = getDisplayedLineMarkers(myFixture.editor.document, myFixture.project)
    val blockMarker = markers.first { it.icon == AllIcons.RunConfigurations.TestState.Run_run }
    return blockMarker.createGutterRenderer() as GutterIconRenderer
  }

  @RequiresEdt
  private fun createGutterEvent(
    action: AnAction,
    place: String,
    uiKind: ActionUiKind = ActionUiKind.NONE,
    editor: Editor = myFixture.editor,
    inputEvent: MouseEvent? = MouseEvent(editor.component, MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, 1, false),
  ): AnActionEvent {
    val dataContext = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, myFixture.project)
      .add(CommonDataKeys.EDITOR, editor)
      .build()
    return AnActionEvent.createEvent(dataContext, action.templatePresentation.clone(), place, uiKind, inputEvent)
  }

  @RequiresEdt
  private fun awaitRunner() {
    PlatformTestUtil.waitWithEventsDispatching("The frontend runner did not execute", { capturingRunner.capturedCommand != null }, 10)
  }

  private class CapturingRunner : MarkdownCodeFenceRunner {
    var capturedDir: String? = "not-captured"
    var capturedCommand: String? = null
    var capturedContext: MarkdownRunnerContext? = null
    var reuseTarget = false
    var acceptsLanguage: (Language?) -> Boolean = { true }
    var runConfiguration = false
    var modifiedCommand: String? = null
    var modifiedContext: MarkdownRunnerContext? = null

    override fun isApplicable(language: Language?): Boolean = acceptsLanguage(language)

    override fun hasRunConfiguration(): Boolean = runConfiguration

    override fun modifyRunConfiguration(command: String, project: Project, context: MarkdownRunnerContext) {
      modifiedContext = context
      modifiedCommand = command
    }

    override fun run(command: String, project: Project, context: MarkdownRunnerContext): Boolean {
      capturedContext = context
      if (reuseTarget) {
        capturedDir = null
        capturedCommand = command
      }
      else {
        context.withWorkingDirectory(project) { workingDirectory ->
          capturedDir = workingDirectory
          capturedCommand = command
        }
      }
      return true
    }

    override fun title() = "Test Runner"
  }

  private class TestBrowserPipe : BrowserPipe {
    private val handlers = mutableMapOf<String, BrowserPipe.Handler>()

    override fun send(type: String, data: String) = Unit

    override fun subscribe(type: String, handler: BrowserPipe.Handler) {
      handlers[type] = handler
    }

    override fun removeSubscription(type: String, handler: BrowserPipe.Handler) {
      handlers.remove(type, handler)
    }

    fun receive(type: String, data: String) {
      check(!handlers.getValue(type).processMessageReceived(data))
    }

    override fun dispose() {
      handlers.clear()
    }
  }
}
