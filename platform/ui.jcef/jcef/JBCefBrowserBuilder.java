// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.SystemInfoRt;
import com.intellij.openapi.util.registry.RegistryManager;
import com.intellij.util.ui.StartupUiUtil;
import com.intellij.util.ui.UnixDesktopEnv;
import org.cef.browser.CefBrowser;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A builder for creating {@link JBCefBrowser}.
 *
 * @author tav
 * @see JBCefBrowser#createBuilder
 */
public class JBCefBrowserBuilder {
  @Nullable JBCefClient myClient;
  @Nullable String myUrl;
  @Nullable CefBrowser myCefBrowser;
  @Nullable JBCefRequestContext myRequestContext;
  @Nullable Boolean myUseClipboardBridge;
  @Nullable JBCefOSRHandlerFactory myOSRHandlerFactory;
  boolean myIsOffScreenRendering = RegistryManager.getInstance().is("ide.browser.jcef.osr.enabled") || JBCefApp.getInstance()
    .isRemoteEnabled();
  boolean myCreateImmediately;
  boolean myEnableOpenDevToolsMenuItem;
  boolean myMouseWheelEventEnable = true;
  boolean myUseCertManager = RegistryManager.getInstance().is("ide.browser.jcef.cert.manager.enabled");
  int myWindowlessFrameRate = RegistryManager.getInstance().intValue("ide.browser.jcef.osr.framerate", 120);

  @ApiStatus.Internal
  boolean isClipboardBridgeUsed() {
    return myUseClipboardBridge != null ? myUseClipboardBridge : isClipboardBridgeUsedByDefault(myIsOffScreenRendering);
  }

  /**
   * Returns whether a browser uses the clipboard bridge when its builder does not call {@link #setUseClipboardBridge(boolean)}.
   * <p>
   * An off-screen browser on Linux uses it with the Wayland Ozone platform, and with the X11 Ozone platform in a KDE
   * session on Wayland. The system property {@code ide.browser.jcef.linux.clipboard.bridge} overrides this.
   * An embedder that turns the bridge off and handles the clipboard of its browsers itself can use it for the same
   * decision.
   *
   * @param isOffScreenRendering whether the browser is rendered off-screen
   */
  @ApiStatus.Internal
  public static boolean isClipboardBridgeUsedByDefault(boolean isOffScreenRendering) {
    return isOffScreenRendering && isClipboardBridgeEnabledByDefault();
  }

  private static boolean isClipboardBridgeEnabledByDefault() {
    if (!SystemInfoRt.isLinux) return false;

    String setting = System.getProperty("ide.browser.jcef.linux.clipboard.bridge");
    if ("true".equals(setting)) return true;
    if ("false".equals(setting)) return false;

    return switch (SettingsHelper.getOzonePlatform()) {
      case HEADLESS -> false;
      case WAYLAND -> true;
      case X11 -> StartupUiUtil.isWayland() && UnixDesktopEnv.CURRENT == UnixDesktopEnv.KDE;
    };
  }

  /**
   * Sets whether the browser is rendered off-screen.
   * <p>
   * When set to {@code true} a buffered rendering is used onto a lightweight Swing component.
   * To override, use {@link #setOSRHandlerFactory(JBCefOSRHandlerFactory)}.
   * <p>
   * When not set (or {@code false}) the windowed mode is used to render the browser.
   *
   * @see #setOSRHandlerFactory(JBCefOSRHandlerFactory)
   */
  public @NotNull JBCefBrowserBuilder setOffScreenRendering(boolean isOffScreenRendering) {
    if (!isOffScreenRendering) {
      if (JBCefApp.getInstance().isRemoteEnabled()) {
        Logger.getInstance(JBCefBrowserBuilder.class).warn("Trying to create windowed browser when remote-mode is enabled. Settings isOffScreenRendering=false will be ignored.");
        myIsOffScreenRendering = true;
        return this;
      }
    }
    myIsOffScreenRendering = isOffScreenRendering;
    return this;
  }

  /**
   * Sets the client.
   * <p>
   * When not set, the default client is created (which will be disposed automatically).
   * <p>
   * The disposal of the provided client is the responsibility of the caller.
   */
  public @NotNull JBCefBrowserBuilder setClient(@Nullable JBCefClient client) {
    myClient = client;
    return this;
  }

  /**
   * Sets the initial URL to load.
   * <p>
   * When not set, no initial URL is loaded.
   *
   * @see JBCefBrowserBase#loadURL(String)
   */
  public @NotNull JBCefBrowserBuilder setUrl(@Nullable String url) {
    myUrl = url;
    return this;
  }

  /**
   * Sets the browser to wrap.
   * <p>
   * When not set, the default browser is created.
   * <p>
   * Use this option to set a browser like DevTools.
   */
  public @NotNull JBCefBrowserBuilder setCefBrowser(@Nullable CefBrowser browser) {
    myCefBrowser = browser;
    return this;
  }

  /**
   * Sets the browser profile. The profile is ignored when this builder wraps an existing CEF browser.
   */
  @ApiStatus.Experimental
  public @NotNull JBCefBrowserBuilder setRequestContext(@Nullable JBCefRequestContext requestContext) {
    myRequestContext = requestContext;
    return this;
  }

  /**
   * Sets whether the native browser should be created immediately.
   * <p>
   * When not set (or {@code false{}}) the native browser is created when the browser's component is added to a UI hierarchy.
   *
   * @see CefBrowser#createImmediately
   * @see JBCefBrowserBase#getComponent
   */
  public @NotNull JBCefBrowserBuilder setCreateImmediately(boolean createImmediately) {
    myCreateImmediately = createImmediately;
    return this;
  }

  /**
   * Sets the OSR handler factory.
   * <p>
   * When not set the {@link JBCefOSRHandlerFactory#DEFAULT} factory is used.
   * <p>
   * Used only with off-screen rendering, otherwise ignored.
   *
   * @see #setOffScreenRendering(boolean)
   */
  public @NotNull JBCefBrowserBuilder setOSRHandlerFactory(@Nullable JBCefOSRHandlerFactory factory) {
    myOSRHandlerFactory = factory;
    return this;
  }

  /**
   * Sets whether the "Open DevTools" item should be present in the context menu.
   * <p>
   * When not set, the item is not present.
   */
  public @NotNull JBCefBrowserBuilder setEnableOpenDevToolsMenuItem(boolean enableOpenDevToolsMenuItem) {
    myEnableOpenDevToolsMenuItem = enableOpenDevToolsMenuItem;
    return this;
  }

  /**
   * @deprecated use {@link JBCefBrowserBuilder#build()} instead
   */
  @Deprecated
  public @NotNull JBCefBrowser createBrowser() {
    return build();
  }

  /**
   * Creates and returns the browser with the set parameters.
   */
  public @NotNull JBCefBrowser build() {
    return JBCefBrowser.create(this);
  }

  /**
   * If {@code true}, the browser will intercept mouse wheel events. Otherwise, the browser won't react on scrolling,
   * and the parent component will handle scroll events.
   * <p>
   * Default is {@code true}.
   */
  public @NotNull JBCefBrowserBuilder setMouseWheelEventEnable(boolean mouseWheelEventEnable) {
    myMouseWheelEventEnable = mouseWheelEventEnable;
    return this;
  }

  /**
   * Set the maximum rate in frames per second (fps) that {@code CefRenderHandler::onPaint}
   * will be called for a windowless browser.
   * The actual fps may be lower if the browser cannot generate frames at the requested rate.
   *
   * @param framerate the maximum frame rate
   * @throws UnsupportedOperationException if not supported
   */
  public @NotNull JBCefBrowserBuilder setWindowlessFramerate(int framerate) {
    myWindowlessFrameRate = framerate;
    return this;
  }

  /**
   * Sets whether to use the IDE CertificateManager for SSL certificate validation and revocation listeners.
   * <p>
   * Default value is controlled by {@code ide.browser.jcef.certManager.enabled} registry key (defaults to {@code false}).
   */
  public @NotNull JBCefBrowserBuilder setUseCertificateManager(boolean useCertManager) {
    myUseCertManager = useCertManager;
    return this;
  }

  /**
   * Sets whether to use the clipboard bridge.
   */
  @ApiStatus.Experimental
  @ApiStatus.Internal
  public @NotNull JBCefBrowserBuilder setUseClipboardBridge(boolean useClipboardBridge) {
    myUseClipboardBridge = useClipboardBridge;
    return this;
  }
}
