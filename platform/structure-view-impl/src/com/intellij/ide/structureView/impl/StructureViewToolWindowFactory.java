// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.structureView.impl;

import com.intellij.ide.structureView.StructureViewFactory;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.MultiProjectToolWindowFactory;
import com.intellij.openapi.wm.ToolWindow;
import org.jetbrains.annotations.NotNull;

/**
 * The Structure tool window. A frame that shows several projects has one Structure tool window, of the frame owner. It shows
 * the structure of the selected file of each project of the frame, see {@link com.intellij.ide.impl.StructureViewWrapperImpl}.
 */
final class StructureViewToolWindowFactory implements MultiProjectToolWindowFactory, DumbAware {
  @Override
  public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
    ((StructureViewFactoryImpl)StructureViewFactory.getInstance(project)).initToolWindow(toolWindow);
  }
}
