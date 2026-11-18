// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.core.icons;

import com.intellij.ui.IconManager;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * NOTE THIS FILE IS AUTO-GENERATED
 * DO NOT EDIT IT BY HAND, run "Generate icon classes" configuration instead
 */
public final class DevkitCoreIcons {
  private static @NotNull Icon load(@NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, DevkitCoreIcons.class.getClassLoader(), cacheKey, flags);
  }
  private static @NotNull Icon load(@NotNull String expUIPath, int expUICacheKey, int expUIFlags, @NotNull String path, int cacheKey, int flags) {
    return IconManager.getInstance().loadRasterizedIcon(path, expUIPath, DevkitCoreIcons.class.getClassLoader(), cacheKey, flags, expUICacheKey, expUIFlags);
  }
  /** 16x16 */ public static final @NotNull Icon Add_sdk = load("icons/expui/addSDK.svg", 560598413, 66, "icons/add_sdk.svg", 641117830, 66);
  /** 16x16 */ public static final @NotNull Icon BackendModule = load("icons/expui/backendModule.svg", 557439390, 66);
  /** 16x16 */ public static final @NotNull Icon FrontendModule = load("icons/expui/frontendModule.svg", -815193685, 66);

  public static final class Gutter {
    /** 12x12 */ public static final @NotNull Icon DescriptionFile = load("icons/expui/gutter/descriptionFile@14x14.svg", 644735525, 66, "icons/gutter/descriptionFile.svg", 1318760137, 66);
    /** 12x12 */ public static final @NotNull Icon Diff = load("icons/expui/gutter/diff@14x14.svg", 1794180576, 66, "icons/gutter/diff.svg", 124039984, 66);
    /** 14x14 */ public static final @NotNull Icon ExtensionPoint = load("icons/gutter/extensionPoint.svg", 1396295071, 66);
    /** 12x12 */ public static final @NotNull Icon Plugin = load("icons/expui/gutter/plugin@14x14.svg", 1366665323, 66, "icons/gutter/plugin.svg", 1850322899, 66);
    /** 12x12 */ public static final @NotNull Icon Properties = load("icons/expui/gutter/properties@14x14.svg", 299869630, 66, "icons/gutter/properties.svg", -818710709, 66);
  }

  /** 16x16 */ public static final @NotNull Icon HotReload = load("icons/expui/hotReload.svg", 1152847728, 66);
  /** 16x16 */ public static final @NotNull Icon Items = load("icons/expui/items.svg", -1922827174, 66);
  /** 16x16 */ public static final @NotNull Icon LegacyPluginModule = load("icons/expui/legacyPluginModule.svg", 1708808352, 66);
  /** 16x16 */ public static final @NotNull Icon PluginModule = load("icons/expui/pluginModule.svg", 1662209782, 66);
  /** 16x16 */ public static final @NotNull Icon PluginV2 = load("icons/expui/pluginV2.svg", -654258637, 66);
  /** 16x16 */ public static final @NotNull Icon ProjectService = load("icons/expui/projectService.svg", -1874664689, 66);
  /** 16x16 */ public static final @NotNull Icon ProjectState = load("icons/expui/projectState.svg", 329241222, 66);
  /** 16x16 */ public static final @NotNull Icon RemoteMapping = load("icons/expui/remoteMapping.svg", 1099857216, 64, "icons/remoteMapping.svg", 1371307852, 66);
  /** 16x16 */ public static final @NotNull Icon Sdk_closed = load("icons/expui/sdkClosed.svg", 774434253, 66, "icons/sdk_closed.svg", -1355048140, 66);
  /** 16x16 */ public static final @NotNull Icon Service = load("icons/expui/service.svg", 865613742, 66);
  /** 16x16 */ public static final @NotNull Icon SharedModule = load("icons/expui/sharedModule.svg", 1430081738, 66);
  /** 16x16 */ public static final @NotNull Icon State = load("icons/expui/state.svg", 889951373, 66);
  /** 16x16 */ public static final @NotNull Icon UpdateIdeFromSources = load("icons/expui/updateIdeFromSources.svg", 1336866577, 66);
}
