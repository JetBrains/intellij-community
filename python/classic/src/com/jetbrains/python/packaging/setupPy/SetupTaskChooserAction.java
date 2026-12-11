// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.setupPy;

import com.intellij.execution.ExecutionException;
import com.intellij.ide.actions.GotoActionBase;
import com.intellij.ide.util.gotoByName.ChooseByNamePopup;
import com.intellij.ide.util.gotoByName.ChooseByNamePopupComponent;
import com.intellij.ide.util.gotoByName.ListChooseByNameModel;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.module.Module;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.pyproject.model.api.PyProjectDataKeys;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectKt;
import com.jetbrains.python.project.PyProjectRootsKt;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.ast.PyAstFile;
import com.jetbrains.python.packaging.PyPackageUtil;
import com.jetbrains.python.run.PythonTask;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;


public class SetupTaskChooserAction extends AnAction {
  public SetupTaskChooserAction() {
    super(PyBundle.messagePointer("python.packaging.run.setup.py.task"));
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    final PyProject pyProject = e.getData(PyProjectDataKeys.PY_PROJECT);
    if (pyProject == null) return;
    // The setup.py tasks are read from the module, see SetupTaskIntrospector.
    @SuppressWarnings("deprecation") final Module module = pyProject.getResidesOnModule();
    final Project project = PyProjectKt.getProject(pyProject);
    final ListChooseByNameModel<SetupTask> model = new ListChooseByNameModel<>(project,
                                                                               PyBundle.message("python.packaging.enter.setup.py.task"),
                                                                               PyBundle.message("python.packaging.no.tasks.found"),
                                                                               SetupTaskIntrospector.getTaskList(module));
    final ChooseByNamePopup popup = ChooseByNamePopup.createPopup(project, model, GotoActionBase.getPsiContext(e));
    popup.setShowListForEmptyPattern(true);

    popup.invoke(new ChooseByNamePopupComponent.Callback() {

      @Override
      public void elementChosen(Object element) {
        if (element != null) {
          final SetupTask task = (SetupTask) element;
          ApplicationManager.getApplication().invokeLater(() -> runSetupTask(task.getName(), module), ModalityState.nonModal());
        }
      }
    }, ModalityState.current(), false);

  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    final PyProject pyProject = e.getData(PyProjectDataKeys.PY_PROJECT);
    e.getPresentation().setEnabled(pyProject != null && PyPackageUtil.hasSetupPy(pyProject) && EvoPyProjectModelKt.getInterpreterIfReady(pyProject) != null);
  }

  private static void runSetupTask(@NlsSafe String taskName, @NotNull Module module) {
    final List<SetupTask.Option> options = SetupTaskIntrospector.getSetupTaskOptions(module, taskName);
    List<String> parameters = new ArrayList<>();
    parameters.add(taskName);
    if (options != null) {
      SetupTaskDialog dialog = new SetupTaskDialog(module.getProject(), taskName, options);
      if (!dialog.showAndGet()) {
        return;
      }
      parameters.addAll(dialog.getCommandLine());
    }
    runSetupTask(taskName, module, parameters);
  }

  public static void runSetupTask(@NlsSafe String taskName, @NotNull Module module, List<String> parameters) {
    try {
      final PyProject pyProject = PyProjectRootsKt.getPyProject(module);
      final PyAstFile setupPy = pyProject != null ? PyPackageUtil.findSetupPy(pyProject) : null;
      if (setupPy == null) return;
      final PythonTask task = new PythonTask(module, taskName);
      final VirtualFile virtualFile = setupPy.getVirtualFile();
      task.setRunnerScript(virtualFile.getPath());
      task.setWorkingDirectory(virtualFile.getParent().getPath());
      task.setParameters(parameters);
      task.setAfterCompletion(() -> StandardFileSystems.local().refresh(true));
      task.run(null, null);
    }
    catch (ExecutionException ee) {
      Messages.showErrorDialog(module.getProject(), PyBundle.message("python.packaging.failed.to.run.task", ee.getMessage()), taskName);
    }
  }
}