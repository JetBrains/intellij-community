// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.project;

import com.intellij.openapi.application.ApplicationManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;

@ApiStatus.Internal
public interface DumbUtil {

  static DumbUtil getInstance() {
    return ApplicationManager.getApplication().getService(DumbUtil.class);
  }

  /**
   * @return true iff one may use file based indices, i.e. project is not in dumb mode, or
   * {@link com.intellij.util.indexing.FileBasedIndex#ignoreDumbMode} was used
   */
  boolean mayUseIndices(@NotNull Project project);

  /**
   * Tells whether the dumb mode of the project has no end.
   * Then no progress can end the dumb mode, so do not show a progress indicator for it.
   *
   * @return true when only a change of the loaded modules can end the dumb mode
   */
  default boolean isDumbModeEndless(@NotNull Project project) {
    return false;
  }

  /**
   * Chooses a dumb mode message for the current product mode.
   *
   * @param nonLightModeMessage the message for modes other than Light mode
   * @param lightModeMessage the message for Light mode
   * @return the message for the current product mode
   */
  @Nls
  String chooseDumbModeMessage(@NotNull @Nls String nonLightModeMessage,
                               @NotNull @Nls String lightModeMessage);

  /**
   * Returns a dumb mode message for the current product mode.
   *
   * @param nonLightModeMessage the message for modes other than Light mode
   * @param lightModeMessage the message for Light mode
   * @return the message for the current product mode
   * @see #chooseDumbModeMessage(String, String)
   */
  static @Nls String dumbModeMessage(@NotNull @Nls String nonLightModeMessage,
                                     @NotNull @Nls String lightModeMessage) {
    return getInstance().chooseDumbModeMessage(nonLightModeMessage, lightModeMessage);
  }
}
