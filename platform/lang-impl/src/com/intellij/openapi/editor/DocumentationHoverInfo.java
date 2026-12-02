// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor;

import com.intellij.lang.documentation.ide.impl.DocumentationBrowser;
import com.intellij.ui.popup.AbstractPopup;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.NotNull;

@Internal
public interface DocumentationHoverInfo {

  @NotNull DocumentationBrowser getBrowser();

  void popupShown(@NotNull Editor editor, @NotNull AbstractPopup popup, boolean jointPopup);
}
