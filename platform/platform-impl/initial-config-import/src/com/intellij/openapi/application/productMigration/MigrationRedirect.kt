// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(LowLevelLocalMachineAccess::class)

package com.intellij.openapi.application.productMigration

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.CommonBundle
import com.intellij.ide.ui.laf.setEarlyNewUiDarkLaF
import com.intellij.idea.ApplicationStartArguments
import com.intellij.idea.WellKnownCommand
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.updateSettings.impl.MigrationKillSwitch
import com.intellij.openapi.updateSettings.impl.installDialogCustomHeader
import com.intellij.ui.AppUIUtil
import com.intellij.ui.ColorUtil
import com.intellij.ui.PopupBorder
import com.intellij.ui.WindowMoveListener
import com.intellij.ui.WindowRoundedCornersManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.io.URLUtil
import com.intellij.util.io.awaitExit
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.jetbrains.annotations.ApiStatus
import java.awt.BorderLayout
import java.awt.Dialog
import java.awt.Frame
import java.awt.Graphics
import java.awt.Toolkit
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.KeyStroke

private val LOG = logger<MigrationRedirect>()

private const val OPEN_TIMEOUT_SECONDS = 30L
// a launcher that cannot start the IDE ends in about a second; the time delays the exit of each redirected start
private const val LINUX_LAUNCHER_WAIT_MILLIS = 3_000L
// the window is 420 wide
private const val WAIT_OPTION = "--wait"
private val GUI_COMMANDS = setOf("diff", "merge")

/**
 * What the migration does with a redirected start. A non-null [content] shows the redirect window.
 * [launcher] is the launcher of the Unified IDE for the current OS, or `null` when the Unified IDE has none.
 */
@ApiStatus.Internal
class MigrationRedirect(val state: MigrationState, val waits: Boolean, val content: MigrationRedirectContent?, val launcher: Path?)

/** What the user selects in the redirect window. */
@ApiStatus.Internal
enum class MigrationRedirectChoice {
  /** The primary button. The window gives it also when it cannot show, because the migration is done. */
  LAUNCH,

  /** Esc or the close button. This IDE exits, and the window shows again at the next start. */
  EXIT,
}

/** The kind of a redirected start. [waits] is `true` when the caller of this IDE waits for the result, so the start shows no window. */
@ApiStatus.Internal
enum class MigrationRedirectStart(val waits: Boolean) {
  /** A start with no argument, or with options, files, projects or a URL, without the `--wait` option. */
  OPEN(waits = false),

  /** A start with the `--wait` option, for example from `git` with this IDE as its editor. */
  OPEN_AND_WAIT(waits = true),

  /** The `diff` or the `merge` command, for example from `git difftool` or `git mergetool`. */
  GUI_COMMAND(waits = true),
}

/**
 * Returns the kind of the start with [args], or `null` when the migration does not redirect it.
 * A known command other than `diff` and `merge` stays in this IDE, because scripts and CI call it.
 * The first argument of a redirected start is an option, a URL, or an existing file or directory in [currentDir].
 * Any other first argument can be the command of a plugin, so this IDE runs it.
 */
@ApiStatus.Internal
fun migrationRedirectStart(args: List<String>, currentDir: Path = Path.of("").toAbsolutePath()): MigrationRedirectStart? {
  val positional = ApplicationStartArguments.stripKnownArguments(migrationRedirectArguments(args, currentDir))
  val first = positional.firstOrNull() ?: return MigrationRedirectStart.OPEN
  if (WellKnownCommand.getCommandFor(positional) != null) {
    return if (first in GUI_COMMANDS) MigrationRedirectStart.GUI_COMMAND else null
  }
  if (first.startsWith("-") || first.contains(URLUtil.SCHEME_SEPARATOR) || existingPath(first, currentDir) != null) {
    return if (WAIT_OPTION in positional) MigrationRedirectStart.OPEN_AND_WAIT else MigrationRedirectStart.OPEN
  }
  LOG.info("the first argument is not a file, the usual start continues: ${first}")
  return null
}

/**
 * The arguments of this start for the Unified IDE.
 * The `-Dkey=value` arguments are meant for this IDE, as in `Main.preprocessArgs`, so they go away.
 * An existing relative path becomes absolute in [currentDir], because the Unified IDE has its own working directory.
 * The first argument of a known command stays.
 */
@ApiStatus.Internal
fun migrationRedirectArguments(args: List<String>, currentDir: Path = Path.of("").toAbsolutePath()): List<String> {
  val arguments = args.filterNot { it.startsWith("-D") && it.contains('=') }
  val positional = ApplicationStartArguments.stripKnownArguments(arguments)
  val commandIndex = if (WellKnownCommand.getCommandFor(positional) != null) arguments.indexOf(positional.first()) else -1
  return arguments.mapIndexed { index, argument ->
    if (index == commandIndex || argument.startsWith("-") || argument.contains(URLUtil.SCHEME_SEPARATOR)) argument
    else existingPath(argument, currentDir)?.toString() ?: argument
  }
}

/** Returns the absolute path of [argument] in [currentDir] when the file exists, else `null`. */
private fun existingPath(argument: String, currentDir: Path): Path? {
  val path = try {
    currentDir.resolve(argument).normalize()
  }
  catch (_: InvalidPathException) {
    return null
  }
  return path.takeIf { Files.exists(it) }
}

/**
 * Returns what the migration does with a start of the kind [start], or `null` for the usual start.
 * Only a valid state with the `moved` status redirects. A `null` [start] reads no file.
 * Only an [MigrationRedirectStart.OPEN] start reads the content copy, and a missing or invalid copy shows no window.
 * A failure is logged and gives `null`, so that the usual start continues.
 * When [isMigrationDisabled] is true, the result is `null`, and no file is read, checked or deleted.
 * [os] selects the launcher of the Unified IDE and the check of the state, see [readMigrationState].
 */
@ApiStatus.Internal
fun loadMigrationRedirect(
  start: MigrationRedirectStart?,
  stateFile: Path = migrationStateFile(),
  isMigrationDisabled: Boolean = MigrationKillSwitch.isActive(),
  os: OS = OS.CURRENT,
): MigrationRedirect? {
  if (start == null || isMigrationDisabled) {
    return null
  }
  try {
    val unchecked = readUncheckedMigrationState(stateFile) ?: return null
    if (unchecked.status != MigrationStatus.MOVED) {
      return null
    }
    val info = readInstalledProductInfo(unchecked.app, os)
    val state = validateMigrationState(unchecked, stateFile, info, os) ?: return null
    if (start.waits) {
      LOG.info("a start that waits for the result, ${state.app} starts with no window")
      return MigrationRedirect(state, waits = true, content = null, launcher = info?.launcher)
    }
    val content = readMigrationRedirectContent(migrationRedirectContentFile(stateFile))
    if (content == null) {
      LOG.info("no valid content copy, ${state.app} starts with no window")
    }
    return MigrationRedirect(state, waits = false, content, launcher = info?.launcher)
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    LOG.warn("the migration redirect check failed, the usual start continues", e)
    return null
  }
}

/**
 * The command that starts the Unified IDE [app] with the `redirect` reason and the arguments of this start, or `null` when [os] has none.
 * A start that [waits] runs [launcher], the launcher of the Unified IDE, on each OS.
 * A start that does not wait starts a new instance with `open` on macOS, and it runs [launcher] on Windows and Linux.
 * A command with the launcher needs a non-null [launcher].
 */
@ApiStatus.Internal
fun migrationRedirectCommand(
  app: Path,
  sourceProduct: String,
  arguments: List<String>,
  launcher: Path?,
  waits: Boolean,
  os: OS = OS.CURRENT,
): List<String>? {
  val launchArguments = migrationLaunchArguments(MigrationLaunchReason.REDIRECT, sourceProduct, arguments)
  if (waits) {
    return launcher?.let { migrationLauncherCommand(it, launchArguments) }
  }
  return when (os) {
    OS.macOS -> macOpenCommand(app, launchArguments)
    OS.Windows, OS.Linux -> launcher?.let { migrationLauncherCommand(it, launchArguments) }
    OS.FreeBSD, OS.OHOS, OS.Other -> null
  }
}

/**
 * Starts the Unified IDE of [redirect] with its [migrationRedirectCommand] for [os].
 * Returns the exit code for this process, or `null` when the start fails or [os] has no command.
 * A start that does not wait gives `0`. On macOS, it waits for `open`.
 * On Windows, it is good when the process of the launcher starts.
 * On Linux, it waits [linuxLauncherWaitMillis] for the launcher, and it is good when [isMigrationLauncherStarted].
 * A start that waits runs the launcher as a child with the standard streams of this process, and gives the exit code of the child.
 * [onStart] runs after the start of the child.
 */
@ApiStatus.Internal
suspend fun launchMigrationRedirect(
  redirect: MigrationRedirect,
  sourceProduct: String,
  arguments: List<String>,
  os: OS = OS.CURRENT,
  linuxLauncherWaitMillis: Long = LINUX_LAUNCHER_WAIT_MILLIS,
  onStart: suspend () -> Unit = {},
): Int? {
  val app = redirect.state.app
  val command = migrationRedirectCommand(app, sourceProduct, arguments, redirect.launcher, redirect.waits, os) ?: run {
    LOG.warn("no command starts ${app} on ${os}, launcher=${redirect.launcher}, waits=${redirect.waits}")
    return null
  }
  if (redirect.waits) {
    val child = startMigrationProcess(command, inheritIO = true, os = os) ?: return null
    onStart()
    val exitCode = child.awaitExit()
    LOG.info("the Unified IDE exited with the code ${exitCode}")
    return exitCode
  }

  return when (os) {
    OS.macOS -> {
      val process = startMigrationProcess(command) ?: return null
      val isStarted = runInterruptible(Dispatchers.IO) { waitForMigrationOpen(process, OPEN_TIMEOUT_SECONDS) }
      if (isStarted) 0 else null
    }
    // no wait: a launcher that cannot start the IDE shows its own message and does not exit
    OS.Windows -> if (startMigrationLauncher(command, os) == null) null else 0
    OS.Linux -> {
      val process = startMigrationLauncher(command, os) ?: return null
      val isStarted = runInterruptible(Dispatchers.IO) { isMigrationLauncherStarted(process, linuxLauncherWaitMillis) }
      if (isStarted) 0 else null
    }
    OS.FreeBSD, OS.OHOS, OS.Other -> null
  }
}

/**
 * The files and the URL that macOS gives to this start as Apple events, for example from Finder or a drop on the Dock icon.
 * [uri] is the last URL, because the IDE opens only one.
 */
@ApiStatus.Internal
class MigrationOpenRequests(val files: List<Path>, val uri: String?) {
  /** The forwarded arguments: the URL first, because the IDE reads a URL only in the first argument, then the absolute file paths. */
  fun toArguments(): List<String> = listOfNotNull(uri) + files.map { it.toAbsolutePath().toString() }
}

/**
 * Shows the redirect window and returns the choice of the user. The application does not exist yet.
 * [setLookAndFeel] sets the look and feel for the window, and its result is closed after the window.
 * [showWindow] gets `true` first: the window then has the title bar of the runtime, when the platform gives it to a dialog.
 * When that call throws, the window shows again with `false`, so with the native title bar.
 * A failure gives [MigrationRedirectChoice.LAUNCH], because the migration is done.
 * It also deletes the content copy, so that the next start does not fail in the same way.
 */
@ApiStatus.Internal
@RequiresEdt
fun showMigrationRedirect(
  content: MigrationRedirectContent,
  stateFile: Path = migrationStateFile(),
  setLookAndFeel: () -> AutoCloseable = ::setEarlyNewUiDarkLaF,
  showWindow: (MigrationRedirectContent, sourceLogo: Icon, targetLogo: Icon, customHeader: Boolean) -> MigrationRedirectChoice =
    ::showRedirectWindow,
): MigrationRedirectChoice {
  var lookAndFeel: AutoCloseable? = null
  val choice = try {
    lookAndFeel = setLookAndFeel()
    // the logo variant follows the real background of the look and feel
    val isDark = ColorUtil.isDark(UIUtil.getPanelBackground())
    val logoSize = JBUI.scale(MIGRATION_LOGO_SIZE)
    val sourceLogo = migrationSvgIcon(content.sourceLogo, logoSize, logoSize, isDark)
    val targetLogo = migrationSvgIcon(content.targetLogo, logoSize, logoSize, isDark)
    LOG.info("the migration redirect window is shown")
    try {
      showWindow(content, sourceLogo, targetLogo, true)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.warn("the migration redirect window cannot show, it shows again with the native title bar", e)
      showWindow(content, sourceLogo, targetLogo, false)
    }
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    LOG.warn("the migration redirect window cannot show, the content copy is deleted, the Unified IDE starts with no window", e)
    deleteLogged(migrationRedirectContentFile(stateFile))
    return MigrationRedirectChoice.LAUNCH
  }
  finally {
    lookAndFeel?.let(::closeLookAndFeel)
  }
  if (choice == MigrationRedirectChoice.EXIT) {
    LOG.info("the user closes the migration redirect window, this IDE exits")
  }
  return choice
}

private fun closeLookAndFeel(lookAndFeel: AutoCloseable) {
  try {
    lookAndFeel.close()
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    LOG.warn("cannot restore the look and feel after the migration redirect window", e)
  }
}

/** A window that throws is disposed, so that it does not stay next to the window of a second try. */
private fun showRedirectWindow(
  content: MigrationRedirectContent,
  sourceLogo: Icon,
  targetLogo: Icon,
  customHeader: Boolean,
): MigrationRedirectChoice {
  val window = MigrationRedirectWindow(content, sourceLogo, targetLogo, customHeader)
  try {
    window.pack()
    window.setLocationRelativeTo(null)
    AppUIUtil.updateAppWindowIcon(window)
    window.isVisible = true
  }
  catch (e: Throwable) {
    window.dispose()
    throw e
  }
  return window.choice
}

/**
 * The modality that makes the redirect window block until the user selects an action.
 * The Wayland toolkit of the runtime does not support a toolkit-modal dialog, and such a dialog returns at once there.
 * No other window exists at that time, so both types block the same windows.
 */
private fun redirectWindowModality(): Dialog.ModalityType {
  val isToolkitModal = Toolkit.getDefaultToolkit().isModalityTypeSupported(Dialog.ModalityType.TOOLKIT_MODAL)
  return if (isToolkitModal) Dialog.ModalityType.TOOLKIT_MODAL else Dialog.ModalityType.APPLICATION_MODAL
}

/**
 * The redirect window after the migration. The server gives all texts and images. The client defines the actions.
 * It is a plain Swing window, because it shows before the application services exist.
 * With [customHeader], it gets the title bar of the runtime when the platform gives it to a dialog.
 * Then the window is not resizable, because a double click on that title bar maximizes a resizable dialog.
 */
private class MigrationRedirectWindow(
  content: MigrationRedirectContent,
  sourceLogo: Icon,
  targetLogo: Icon,
  customHeader: Boolean,
) : JDialog(null as Frame?, content.texts.windowTitle, redirectWindowModality()) {
  var choice: MigrationRedirectChoice = MigrationRedirectChoice.EXIT
    private set

  init {
    val texts = content.texts
    defaultCloseOperation = DISPOSE_ON_CLOSE

    val textFont = JBFont.label()
    val primary = plainTextButton(texts.primaryButton) { close(MigrationRedirectChoice.LAUNCH) }
    primary.font = textFont
    // the window has no title bar, so the Cancel button is the visible way out; it does what Esc does
    val cancel = plainTextButton(texts.cancelButton ?: CommonBundle.getCancelButtonText()) { close(MigrationRedirectChoice.EXIT) }
    cancel.font = textFont

    // BoxLayout, not FlowLayout: FlowLayout adds its gap also at both ends, which moves the buttons from the right inset
    val buttons = JPanel().apply {
      layout = BoxLayout(this, BoxLayout.X_AXIS)
      isOpaque = false
      add(cancel)
      add(Box.createHorizontalStrut(JBUI.scale(8)))
      add(primary)
    }
    val bar = JPanel(BorderLayout()).apply {
      border = JBUI.Borders.empty(8, MIGRATION_SIDE_INSET, 16, MIGRATION_SIDE_INSET)
      add(buttons, BorderLayout.EAST)
    }

    val width = maxOf(JBUI.scale(texts.width - 2 * MIGRATION_SIDE_INSET), bar.preferredSize.width - JBUI.scale(2 * MIGRATION_SIDE_INSET))
    val message = migrationHeaderPanel(sourceLogo, targetLogo, texts.title, texts.body, width).apply {
      border = JBUI.Borders.empty(MIGRATION_TOP_INSET, MIGRATION_SIDE_INSET, 24, MIGRATION_SIDE_INSET)
    }

    // the picture is drawn under the text, at the top right corner, as in the offer window
    val isDark = ColorUtil.isDark(UIUtil.getPanelBackground())
    val background = content.background?.let { MigrationBackground(it) { isDark } }
    val center = object : JPanel(BorderLayout()) {
      override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        background?.paint(this, g, this.width, this.height)
      }
    }.apply { add(message, BorderLayout.CENTER) }

    contentPane = JPanel(BorderLayout()).apply {
      add(center, BorderLayout.CENTER)
      add(bar, BorderLayout.SOUTH)
    }

    rootPane.defaultButton = primary
    // Cancel is first in the focus order and gets the focus: the focused button is the second most popular one, the default button is the primary one
    rootPane.registerKeyboardAction({ close(MigrationRedirectChoice.EXIT) }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                                    JComponent.WHEN_IN_FOCUSED_WINDOW)
    // the getter creates the context; the protected AWT field of the same name stays null until then
    getAccessibleContext().accessibleDescription = texts.body
    // no title bar, as the offer window: a card with a thin border that moves by its content, and Esc as the way out
    isUndecorated = true
    rootPane.windowDecorationStyle = JRootPane.NONE
    rootPane.border = PopupBorder.Factory.create(true, true)
    WindowMoveListener(contentPane as JComponent).installTo(contentPane as JComponent)
    pack()
    setLocationRelativeTo(null)
    // the rounded corners need the services of the platform, so a failure leaves square corners and does not stop the window
    runCatching { WindowRoundedCornersManager.setRoundedCorners(this) }
  }

  private fun close(choice: MigrationRedirectChoice) {
    this.choice = choice
    dispose()
  }
}
