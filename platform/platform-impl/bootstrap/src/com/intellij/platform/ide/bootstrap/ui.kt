// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(LowLevelLocalMachineAccess::class)
package com.intellij.platform.ide.bootstrap

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.diagnostic.runActivity
import com.intellij.ide.AssertiveRepaintManager
import com.intellij.ide.BootstrapBundle
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ui.html.createGlobalStyleSheet
import com.intellij.ide.ui.laf.LookAndFeelThemeAdapter
import com.intellij.ide.ui.laf.createBaseLaF
import com.intellij.ide.ui.laf.isLinuxSystemFontCached
import com.intellij.ide.ui.laf.isLinuxSystemFontWithoutGtkLaf
import com.intellij.ide.ui.laf.preloadDefaultUiFont
import com.intellij.ide.ui.laf.readCachedLinuxSystemFont
import com.intellij.ide.ui.laf.readLinuxSystemFont
import com.intellij.ide.ui.laf.refreshLinuxSystemFontCache
import com.intellij.idea.AppExitCodes
import com.intellij.openapi.application.ex.ApplicationInfoEx
import com.intellij.openapi.application.impl.AWTExceptionHandler
import com.intellij.openapi.application.setUserInteractiveQosForEdt
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.wm.WeakFocusStackManager
import com.intellij.openapi.wm.impl.EarlyProjectFrame
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.platform.icons.impl.intellij.IntelliJIconManager
import com.intellij.ui.AppUIUtil
import com.intellij.ui.IconManager
import com.intellij.ui.icons.CoreIconManager
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.intellij.util.ui.RawSwingDispatcher
import com.intellij.util.ui.StartupUiUtil
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.lang.invoke.MethodHandles
import javax.swing.JOptionPane
import javax.swing.RepaintManager
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.plaf.FontUIResource
import kotlin.system.exitProcess

internal suspend fun initUi(initAwtToolkitJob: Job, isHeadless: Boolean, asyncScope: CoroutineScope) {
  // IdeaLaF uses AllIcons - icon manager must be activated
  if (!isHeadless) {
    span("icon manager activation") {
      val iconManager = CoreIconManager()
      IconManager.activate(iconManager)
    }
    span("new icon manager activation") {
      IntelliJIconManager.activate()
    }
  }

  initAwtToolkitJob.join()

  // the font manager setup needs only the toolkit, so it runs in parallel with the plugin loading and the base LaF creation
  val defaultUiFontJob = if (isHeadless) null else {
    asyncScope.launch(CoroutineName("default UI font preloading") + Dispatchers.IO) {
      span("default UI font preloading") {
        preloadDefaultUiFont()
      }
    }
  }

  val linuxSystemFontDeferred = if (isHeadless || OS.CURRENT != OS.Linux || !isLinuxSystemFontWithoutGtkLaf) null else {
    asyncScope.async(CoroutineName("system font reading") + Dispatchers.IO) {
      val cachedFont = if (isLinuxSystemFontCached) readCachedLinuxSystemFont() else null
      if (cachedFont == null) {
        readLinuxSystemFont()
      }
      else {
        // the desktop settings initialize off the startup path and refresh the stored font for the next start
        asyncScope.launch(CoroutineName("system font cache refreshing") + Dispatchers.IO) {
          refreshLinuxSystemFontCache()
        }
        cachedFont
      }
    }
  }

  // SwingDispatcher must be used after Toolkit init
  span("initUi", RawSwingDispatcher) {
    initLafAndScale(isHeadless, linuxSystemFontDeferred)
  }

  if (defaultUiFontJob != null) {
    asyncScope.launch(CoroutineName("system fonts loading") + Dispatchers.IO) {
      // the scan starts after the preload, so the preload does not compete with the scan
      defaultUiFontJob.join()
      // forces loading of all system fonts; the following statement alone might not do it (see JBR-1825)
      Font("N0nEx1st5ntF0nt", Font.PLAIN, 1).family
      // caches available font family names for the default locale to speed up editor reopening (see `ComplementaryFontsRegistry`)
      GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames
    }
  }
}

internal suspend fun configureCssUiDefaults() {
  withContext(RawSwingDispatcher) {
    val uiDefaults = span("app-specific laf state initialization") { UIManager.getDefaults() }
    span("html style patching") {
      // create a separate copy for each case
      val globalStyleSheet = createGlobalStyleSheet()
      uiDefaults["javax.swing.JLabel.userStyleSheet"] = globalStyleSheet
      uiDefaults["HTMLEditorKit.jbStyleSheet"] = globalStyleSheet
    }
  }
}

private suspend fun initLafAndScale(isHeadless: Boolean, linuxSystemFontDeferred: Deferred<FontUIResource?>?) {
  if (!isHeadless) {
    span("graphics environment checking") {
      if (GraphicsEnvironment.getLocalGraphicsEnvironment().isHeadlessInstance) {
        StartupErrorReporter.showError(BootstrapBundle.message("bootstrap.error.title.start.failed"), BootstrapBundle.message("bootstrap.error.message.no.graphics"))
        exitProcess(AppExitCodes.NO_GRAPHICS)
      }
    }
  }

  if (linuxSystemFontDeferred != null && EarlyProjectFrame.isExpected) {
    // the EDT idles while the system font is read: the early frame is created in that gap and shown once the scale is known
    SwingUtilities.invokeLater { EarlyProjectFrame.create() }
  }

  // we don't need Idea LaF to show splash, but we do need some base LaF to compute system font data (see below for what)
  val baseLaF = span("base LaF creation") {
    createBaseLaF(linuxSystemFont = linuxSystemFontDeferred?.await())
  }
  span("base LaF initialization") {
    // LaF is useless until initialized (`getDefaults` "should only be invoked ... after `initialize` has been invoked.")
    baseLaF.initialize()
    LookAndFeelThemeAdapter.preInitializedBaseLaf.compareAndSet(null, baseLaF)
  }

  // to compute the system scale factor on non-macOS (JRE HiDPI is not enabled), we need to know system font data,
  // and to compute system font data, we need to know `Label.font` UI default (that's why we compute base LaF first)
  if (!isHeadless && OS.CURRENT != OS.macOS) {
    JBUIScale.preload {
      runActivity("base LaF defaults getting") { baseLaF.defaults }
    }
  }
}

internal fun scheduleInitAwtToolkit(scope: CoroutineScope, lockSystemDirsJob: Job, busyThread: Thread): Job {
  val task = scope.launch {
    // this should happen before UI initialization - if we're not going to show the UI (in case another IDE instance is already running),
    // we shouldn't initialize AWT toolkit to avoid unnecessary focus stealing and space switching on macOS.
    if (OS.CURRENT == OS.macOS) {
      lockSystemDirsJob.join()
    }

    launch(CoroutineName("initAwtToolkit")) {
      initAwtToolkit(busyThread)
    }
  }
  return task
}

private suspend fun initAwtToolkit(busyThread: Thread) {
  checkHiDPISettings()

  System.setProperty("sun.awt.noerasebackground", "true")
  // mute system Cmd+`/Cmd+Shift+` shortcuts on macOS to avoid a conflict with corresponding platform actions (JBR-specific option)
  if (System.getProperty("apple.awt.captureNextAppWinKey") == null) {
    System.setProperty("apple.awt.captureNextAppWinKey", "true")
  }

  span("awt toolkit creating") {
    Toolkit.getDefaultToolkit()
  }

  span("awt auto shutdown configuring") {
    // Make EDT to always persist while the main thread is alive.
    // Otherwise, it's possible to have EDT being terminated by [AWTAutoShutdown], which will break a `ReadMostlyRWLock` instance.
    // [AWTAutoShutdown.notifyThreadBusy(Thread)] will put the main thread into the thread map,
    // and thus will effectively disable auto shutdown behavior for this application.
    try {
      @Suppress("JAVA_MODULE_DOES_NOT_EXPORT_PACKAGE")
      sun.awt.AWTAutoShutdown.getInstance().notifyThreadBusy(busyThread)
    }
    catch (e: IllegalAccessError) {
      throw RuntimeException(
        "Required '--add-opens' options weren't added to JVM arguments." +
        " If you're running the IDE from sources, most probably it means that the 'DevKit' plugin isn't enabled",
      e)
    }
  }

  // required for both UI scale computation and base LaF
  span("GraphicsEnvironment init") {
    GraphicsEnvironment.getLocalGraphicsEnvironment()
  }
}

internal fun scheduleInitIdeEventQueue(scope: CoroutineScope, initAwtToolkit: Job, isHeadless: Boolean): Job = scope.launch {
  initAwtToolkit.join()
  withContext(RawSwingDispatcher) {
    replaceIdeEventQueue(isHeadless)
  }
}

// the method must be called on EDT
private suspend fun replaceIdeEventQueue(isHeadless: Boolean) {
  span("event queue replacing") {
    // replace system event queue
    IdeEventQueue.getInstance()
    // do not crash AWT on exceptions
    AWTExceptionHandler.register()
  }

  if (!isHeadless && System.getProperty("idea.check.swing.threading").toBoolean()) {
    span("repaint manager set") {
      logger<RepaintManager>().info("Setting RepaintManager to AssertiveRepaintManager")
      RepaintManager.setCurrentManager(AssertiveRepaintManager())
    }
  }

  span("set QoS for EDT") {
    if (!isHeadless && setUserInteractiveQosForEdt) {
      withContext(Dispatchers.IO) {
        UiThreadPriority.adjust()
      }
    }
  }
}

@VisibleForTesting
@ApiStatus.Internal
fun checkHiDPISettings() {
  if (!System.getProperty("hidpi", "true").toBoolean()) {
    // suppress JRE-HiDPI mode
    System.setProperty("sun.java2d.uiScale.enabled", "false")
  }
}

// must happen after initUi
internal fun scheduleUpdateFrameClassAndWindowIcon(
  scope: CoroutineScope,
  initAwtToolkitJob: Job,
  initUiScale: Job,
  initLafJob: Job,
  appInfoDeferred: Deferred<ApplicationInfoEx>,
) {
  scope.launch {
    initAwtToolkitJob.join()

    launch(CoroutineName("SVG classes preloading")) {
      preloadSvgClasses()
    }

    if (StartupUiUtil.isXToolkit()) {
      launch(CoroutineName("frame class updating")) {
        appInfoDeferred.join()
        try {
          val toolkit = Toolkit.getDefaultToolkit()
          val aClass = toolkit.javaClass
          if (aClass.name == "sun.awt.X11.XToolkit") {
            MethodHandles.privateLookupIn(aClass, MethodHandles.lookup())
              .findStaticSetter(aClass, "awtAppClassName", String::class.java)
              .invoke(AppUIUtil.getFrameClass())
          }
        }
        catch (e: Throwable) {
          logger<AppStarter>().warn("Failed to set WM frame class in XToolkit: $e")
        }
      }
    }
    else if (StartupUiUtil.isWaylandToolkit()) {
      appInfoDeferred.join()
      System.setProperty("awt.app.id", AppUIUtil.getFrameClass())
    }

    // `updateWindowIcon` should be called after `initUiJob`, because it uses computed system font data for scale context
    if (!AppUIUtil.isWindowIconAlreadyExternallySet()) {
      launch {
        initUiScale.join()
        appInfoDeferred.join()
        // the EDT initializes the LaF first: the application loading waits for it, and no window needs the icon before the first frame
        initLafJob.join()
        // the rendering keeps its place after the LaF initialization; it draws into plain images, so the EDT only sets them
        span("window icon rendering") {
          AppUIUtil.renderAppWindowIconImages()
        }
        // Early Java2D/SVG icon rendering must not race splash peer creation.
        span("update window icon", RawSwingDispatcher) {
          AppUIUtil.updateAppWindowIcon(JOptionPane.getRootFrame())
        }
      }
    }

    launch(RawSwingDispatcher) {
      WeakFocusStackManager.getInstance()
    }
  }
}

/**
 * Loads the SVG parser and renderer classes off the EDT on every OS, so the EDT does not load them with the first icon.
 * The preloading renders nothing and touches no Java2D class, so it may run while the EDT creates the splash.
 */
private suspend fun preloadSvgClasses() {
  try {
    val classLoader = span("SVG parser classes preloading") {
      preloadSvgParserClasses()
    }
    span("SVG renderer classes preloading") {
      preloadSvgRendererClasses(classLoader)
    }
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    logger<AppStarter>().warn("Cannot preload the SVG classes", e)
  }
}
