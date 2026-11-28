// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.spellchecker;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.python.pyproject.model.api.PyProjectDataKeys;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectKt;
import com.jetbrains.python.project.PyProjectRootsKt;
import org.jetbrains.annotations.NotNull;

import java.util.List;


public class PythonSpellcheckerGenerateDictionariesAction extends AnAction {
  @Override
  public void update(@NotNull AnActionEvent e) {
    PyProject pyProject = e.getData(PyProjectDataKeys.PY_PROJECT);
    e.getPresentation().setEnabled(pyProject != null && EvoPyProjectModelKt.getInterpreterIfReady(pyProject) != null);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    PyProject pyProject = e.getData(PyProjectDataKeys.PY_PROJECT);
    if (pyProject == null) {
      return;
    }
    List<VirtualFile> contentRoots = PyProjectRootsKt.getContentRoots(pyProject);
    if (contentRoots.isEmpty()) {
      return;
    }
    PythonInterpreter interpreter = EvoPyProjectModelKt.getInterpreterIfReady(pyProject);
    if (interpreter == null) {
      return;
    }

    final PythonSpellcheckerDictionaryGenerator generator = new PythonSpellcheckerDictionaryGenerator(PyProjectKt.getProject(pyProject),
                                                                                                      contentRoots.get(0).getPath() + "/dicts");

    VirtualFile[] roots = PythonInterpreterExtKt.getClassRoots(interpreter);
    for (VirtualFile root : roots) {
      if (root.getName().equals("Lib")) {
        generator.addFolder("python", root);
        generator.excludeFolder(root.findChild("test"));
        generator.excludeFolder(root.findChild(PyNames.SITE_PACKAGES));
      }
      else if (root.getName().equals(PyNames.SITE_PACKAGES)) {
        VirtualFile djangoRoot = root.findChild("django");
        if (djangoRoot != null) {
          generator.addFolder("django", djangoRoot);
        }
      }
    }

    generator.generate();
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }
}