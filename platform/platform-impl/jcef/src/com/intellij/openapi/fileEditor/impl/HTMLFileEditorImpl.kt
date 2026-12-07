// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.CommonBundle
import com.intellij.ide.BrowserUtil
import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.MultiPanel
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.IdeUrlTrackingParametersProvider
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.runAndLogException
import com.intellij.openapi.editor.EditorBundle
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.impl.HTMLEditorProvider.ResourceHandler.Resource
import com.intellij.openapi.fileEditor.impl.HTMLEditorProvider.ResourceHandler.ResourceRequest
import com.intellij.openapi.fileEditor.impl.HTMLEditorProvider.ResourceHandler.ResourceResponse
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBar
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.ide.impl.jcef.JcefSearchSession
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.components.JBLoadingPanel
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowserBase.ErrorPage
import com.intellij.ui.jcef.JBCefClient
import com.intellij.ui.jcef.JBCefJSQuery
import com.intellij.ui.jcef.JCEFHtmlPanel
import com.intellij.util.ui.EdtInvocationManager
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.callback.CefCallback
import org.cef.callback.CefQueryCallback
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefMessageRouterHandlerAdapter
import org.cef.handler.CefRequestHandler
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandler
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import java.awt.BorderLayout
import java.beans.PropertyChangeListener
import java.io.InputStream
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration.Companion.milliseconds

private const val LOADING_KEY = 1
private const val CONTENT_KEY = 0
private const val URL_LOADING_TIMEOUT_MS = 10000

internal class HTMLFileEditorImpl(
  private val project: Project,
  private val file: LightVirtualFile,
  private val request: HTMLEditorProvider.Request,
) : UserDataHolderBase(), HTMLEditorProvider.HTMLFileEditor {
  private val loadingPanel = JBLoadingPanel(BorderLayout(), this)
  private val contentPanel = JCEFHtmlPanel(true, null, null).apply {
    jbCefClient.setProperty(JBCefClient.Properties.JS_QUERY_POOL_SIZE, 2)
  }
  private val contentWithSearchBar = JPanel(BorderLayout()).apply { add(contentPanel.component, BorderLayout.CENTER) }
  private var searchSession: Deferred<JcefSearchSession>? = null
  private val timeoutJob = AtomicReference<Job>()
  private val initial = AtomicBoolean(true)
  private val navigating = AtomicBoolean(false)
  private val htmlTabScope = service<CoreUiCoroutineScopeHolder>().coroutineScope.childScope("HTMLFileEditorImpl[${file.name}]")
  private var jsRouter: CefMessageRouter? = null
  private var requestHandler: CefRequestHandler? = null

  private val multiPanel = object : MultiPanel() {
    override fun create(key: Int): JComponent {
      return when (key) {
        LOADING_KEY -> loadingPanel
        CONTENT_KEY -> contentWithSearchBar
        else -> throw IllegalArgumentException("Unknown key: ${key}")
      }
    }

    override fun select(key: Int, now: Boolean): ActionCallback {
      val callback = super.select(key, now)
      if (key == CONTENT_KEY) {
        UIUtil.invokeLaterIfNeeded { contentPanel.component.requestFocusInWindow() }
      }
      return callback
    }
  }

  init {
    loadingPanel.setLoadingText(CommonBundle.getLoadingTreeNodeText())

    Disposer.register(this, contentPanel)

    contentPanel.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
      override fun onLoadingStateChange(browser: CefBrowser, isLoading: Boolean, canGoBack: Boolean, canGoForward: Boolean) {
        if (initial.get()) {
          if (isLoading) {
            EdtInvocationManager.getInstance().invokeLater {
              loadingPanel.startLoading()
              multiPanel.select(LOADING_KEY, true)
            }
          }
          else {
            timeoutJob.getAndSet(null)?.cancel()
            initial.set(false)
            EdtInvocationManager.getInstance().invokeLater {
              loadingPanel.stopLoading()
              multiPanel.select(CONTENT_KEY, true)
            }
          }
        }
      }
    }, contentPanel.cefBrowser)

    contentPanel.jbCefClient.addRequestHandler(object : CefRequestHandlerAdapter() {
      override fun onBeforeBrowse(browser: CefBrowser, frame: CefFrame, request: CefRequest, userGesture: Boolean, isRedirect: Boolean): Boolean {
        if (userGesture) {
          navigating.set(true)
          browse(request.url)
          return true
        }
        else {
          return false
        }
      }
    }, contentPanel.cefBrowser)

    contentPanel.jbCefClient.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
      override fun onBeforePopup(browser: CefBrowser, frame: CefFrame, targetUrl: String, targetFrameName: String?): Boolean {
        browse(targetUrl)
        return true
      }
    }, contentPanel.cefBrowser)

    val queryHandler = request.queryHandler
    if (queryHandler != null) {
      val framePolicy = when {
        request.html != null -> JBCefJSQuery.FramePolicy.mainFrameOf("file://")
        request.trustedOrigins.isNotEmpty() -> JBCefJSQuery.FramePolicy.mainFrameOf(*request.trustedOrigins.toTypedArray())
        else -> JBCefJSQuery.FramePolicy.mainFrame()
      }
      val config = CefMessageRouter.CefMessageRouterConfig(HTMLEditorProvider.JS_FUNCTION_NAME, "${HTMLEditorProvider.JS_FUNCTION_NAME}Cancel")
      jsRouter = JBCefApp.getInstance().createMessageRouter(config).apply {
        addHandler(framePolicy.guard(contentPanel, object : CefMessageRouterHandlerAdapter() {
          override fun onQuery(browser: CefBrowser, frame: CefFrame, id: Long, request: String?, persistent: Boolean, callback: CefQueryCallback): Boolean {
            htmlTabScope.launch {
              runCatching { queryHandler.query(id, request ?: "") }
                .onSuccess { callback.success(it) }
                .onFailure {
                  if (it is CancellationException) ensureActive()
                  callback.failure(-1, "${it.javaClass}: ${it.message}")
                }
            }
            return true
          }
        }), true)
      }
      contentPanel.jbCefClient.cefClient.addMessageRouter(jsRouter)
    }

    request.requestHandler?.let { handler ->
      val coroutineScope = htmlTabScope.childScope("HTMLFileEditorResourceHandler", Dispatchers.IO)

      requestHandler = object : CefRequestHandlerAdapter() {
        private val REQUEST_HANDLER = object : CefResourceRequestHandlerAdapter() {
          override fun getResourceHandler(browser: CefBrowser?, frame: CefFrame?, request: CefRequest): CefResourceHandler {
            return HTMLFileEditorResourceHandler(handler, coroutineScope)
          }
        }

        override fun getResourceRequestHandler(
          browser: CefBrowser?,
          frame: CefFrame?,
          request: CefRequest?,
          isNavigation: Boolean,
          isDownload: Boolean,
          requestInitiator: String?,
          disableDefaultHandling: BoolRef?,
        ): CefResourceRequestHandler? {
          val uri = request?.url?.toURIOrNull()
          return if (uri != null && handler.shouldInterceptRequest(ResourceRequest(uri))) REQUEST_HANDLER else null
        }
      }

      contentPanel.jbCefClient.addRequestHandler(this.requestHandler!!, contentPanel.cefBrowser)
    }

    contentPanel.jbCefClient.addDisplayHandler(object : CefDisplayHandlerAdapter() {
      override fun onStatusMessage(browser: CefBrowser, text: @NlsSafe String) = StatusBar.Info.set(text, project)
      override fun onAddressChange(browser: CefBrowser, frame: CefFrame?, newUrl: String) {
        if (!initial.get() && request.currentUrl != newUrl) {
          request.apply {
            onUrlChanged(currentUrl, newUrl)
            currentUrl = newUrl
          }
        }
      }
    }, contentPanel.cefBrowser)

    contentPanel.setErrorPage { errorCode, errorText, failedUrl ->
      if (errorCode == CefLoadHandler.ErrorCode.ERR_ABORTED && navigating.getAndSet(false)) {
        null
      }
      else {
        ErrorPage.DEFAULT.create(errorCode, errorText, failedUrl)
      }
    }

    DumbAwareAction.create { showSearchBar() }
      .registerCustomShortcutSet(CommonShortcuts.getFind(), contentWithSearchBar, this)

    multiPanel.select(CONTENT_KEY, true)

    val html = request.html
    if (html != null) {
      contentPanel.loadHTML(html, request.url ?: "about:blank")
    }
    else {
      val timeoutText = request.timeoutHtml ?: EditorBundle.message("message.html.editor.timeout")
      timeoutJob.set(htmlTabScope.launch {
        delay(Registry.intValue("html.editor.timeout", URL_LOADING_TIMEOUT_MS).milliseconds)
        withContext(Dispatchers.EDT) { contentPanel.loadHTML(timeoutText) }
      })
      contentPanel.loadURL(request.url!!)
    }
  }

  private fun showSearchBar() {
    val session = searchSession ?: htmlTabScope.async(Dispatchers.EDT) {
      val created = JcefSearchSession.create(project, contentPanel, contentPanel.component, htmlTabScope)
      contentWithSearchBar.add(created.component, BorderLayout.NORTH)
      contentWithSearchBar.revalidate()
      created
    }.also { searchSession = it }
    htmlTabScope.launch(Dispatchers.EDT) {
      session.await().showSearchBar()
    }
  }

  private fun browse(url: String) = BrowserUtil.browse(IdeUrlTrackingParametersProvider.getInstance().augmentUrl(url))

  override fun getComponent(): JComponent = multiPanel

  override fun getPreferredFocusedComponent(): JComponent = multiPanel

  override fun getName(): String = IdeBundle.message("tab.title.html.preview")

  override fun setState(state: FileEditorState) {}

  override fun isModified(): Boolean = false

  override fun isValid(): Boolean = true

  override fun addPropertyChangeListener(listener: PropertyChangeListener) {}

  override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

  override fun dispose() {
    htmlTabScope.cancel()
    jsRouter?.let { router ->
      contentPanel.jbCefClient.cefClient.removeMessageRouter(router)
      router.dispose()
    }
    requestHandler?.let { handler ->
      contentPanel.jbCefClient.removeRequestHandler(handler, contentPanel.cefBrowser)
    }
  }

  override fun getFile(): VirtualFile = file
}

internal class HTMLFileEditorResourceHandler(val handler: HTMLEditorProvider.ResourceHandler, parentCoroutineScope: CoroutineScope) : CefResourceHandlerAdapter() {
  private var myStream: InputStream? = null
  private val coroutineScope: CoroutineScope = parentCoroutineScope.childScope("HTMLFileEditorResourceHandler")
  private lateinit var resourceResponse: ResourceResponse
  private lateinit var resource: Resource

  override fun processRequest(request: CefRequest, callback: CefCallback): Boolean {
    val uri = request.url.toURIOrNull() ?: return false.also { callback.cancel() }
    coroutineScope.launch {
      logger.runAndLogException {
        resourceResponse = handler.handleResourceRequest(ResourceRequest(uri))
        if(resourceResponse is ResourceResponse.HandleResource) resource = (resourceResponse as ResourceResponse.HandleResource).resource
        callback.Continue()
      } ?: return@launch callback.cancel()
    }
    return true
  }

  override fun getResponseHeaders(response: CefResponse, responseLength: IntRef?, redirectUrl: StringRef?) {
    when(resourceResponse) {
      is ResourceResponse.HandleResource -> {
        response.mimeType = resource.mimeType
        response.status = 200
      }
      ResourceResponse.NotFound -> {
        response.status = 404
      }
    }
  }

  override fun readResponse(dataOut: ByteArray, bytesToRead: Int, bytesRead: IntRef, callback: CefCallback): Boolean {
    if (myStream == null) {
      when (resourceResponse) {
        ResourceResponse.NotFound -> return false.also { callback.cancel() }
        is ResourceResponse.HandleResource -> {
          bytesRead.set(0)
          coroutineScope.launch {
            myStream = logger.runAndLogException { resource.getResourceStream() } ?: return@launch callback.cancel()
            callback.Continue()
          }
          return true
        }
      }
    }

    try {
      bytesRead.set(myStream!!.read(dataOut, 0, bytesToRead))
      if (bytesRead.get() != -1) {
        return true
      }
    }
    catch (e: Exception) {
      logger.error(e)
      callback.cancel()
    }
    bytesRead.set(0)
    logger.runAndLogException { myStream?.close() }
    return false
  }

  override fun cancel() {
    coroutineScope.cancel()
    logger.runAndLogException { myStream?.close() }
  }
}

private fun String.toURIOrNull() = runCatching { URI(this) }.getOrHandleException { logger.trace(it) }

private val logger = logger<HTMLFileEditorImpl>()
