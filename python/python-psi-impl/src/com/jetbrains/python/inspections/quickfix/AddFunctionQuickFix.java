// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix;

import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.ModTemplateBuilder;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.IncorrectOperationException;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.inspections.PyInspectionExtension;
import com.jetbrains.python.psi.PyArgumentList;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyKeywordArgument;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.impl.ParamHelper;
import com.jetbrains.python.psi.impl.PyFunctionBuilder;
import com.jetbrains.python.psi.types.PyModuleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Adds a missing top-level function to a module.
 *
 * @see AddMethodQuickFix AddMethodQuickFix
 */
@ApiStatus.Internal
public class AddFunctionQuickFix extends ModCommandQuickFix {

  private final String myIdentifier;
  private final String myModuleName;

  public AddFunctionQuickFix(@NotNull String identifier, String moduleName) {
    myIdentifier = identifier;
    myModuleName = moduleName;
  }

  @Override
  public @NotNull String getName() {
    return PyPsiBundle.message("QFIX.create.function.in.module", myIdentifier, myModuleName);
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("QFIX.NAME.create.function.in.module");
  }

  @Override
  public @NotNull ModCommand perform(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
    final PsiElement problemElement = descriptor.getPsiElement();
    if (!(problemElement instanceof PyQualifiedExpression)) return ModCommand.nop();
    PyExpression qualifier = ((PyQualifiedExpression)problemElement).getQualifier();
    if (qualifier == null) {
      final PyFromImportStatement fromImport = PsiTreeUtil.getParentOfType(problemElement, PyFromImportStatement.class);
      if (fromImport == null) return ModCommand.nop();
      qualifier = fromImport.getImportSource();
    }
    if (qualifier == null) return ModCommand.nop();
    final PyType type = TypeEvalContext.userInitiated(problemElement.getProject(), problemElement.getContainingFile()).getType(qualifier);
    if (!(type instanceof PyModuleType)) return ModCommand.nop();
    final PyFile module = ((PyModuleType)type).getModule();
    // try to at least match parameter count
    // TODO: get parameter style from code style
    PyFunctionBuilder builder = new PyFunctionBuilder(myIdentifier, problemElement);
    PsiElement problemParent = problemElement.getParent();
    if (problemParent instanceof PyCallExpression) {
      PyArgumentList arglist = ((PyCallExpression)problemParent).getArgumentList();
      if (arglist == null) return ModCommand.nop();
      final PyExpression[] args = arglist.getArguments();
      for (PyExpression arg : args) {
        if (arg instanceof PyKeywordArgument) { // foo(bar) -> def foo(bar_1)
          builder.parameter(((PyKeywordArgument)arg).getKeyword());
        }
        else if (arg instanceof PyReferenceExpression refex) {
          builder.parameter(refex.getReferencedName());
        }
        else { // use a boring name
          builder.parameter("param");
        }
      }
    }
    else if (problemParent != null) {
      for (PyInspectionExtension extension : PyInspectionExtension.EP_NAME.getExtensionList()) {
        List<String> params = extension.getFunctionParametersFromUsage(problemElement);
        if (params != null) {
          for (String param : params) {
            builder.parameter(param);
          }
          break;
        }
      }
    }
    // else: no arglist, use empty args

    return ModCommand.psiUpdate(module, (file, updater) -> {
      try {
        // add to the bottom
        final PyFunction function = (PyFunction)file.add(builder.buildFunction());
        startTemplate(function, updater);
      }
      catch (IncorrectOperationException ignored) {
        updater.cancel(PyPsiBundle.message("QFIX.failed.to.add.function"));
      }
    });
  }

  private static void startTemplate(@NotNull PyFunction method, @NotNull ModPsiUpdater updater) {
    final ModTemplateBuilder builder = updater.templateBuilder();
    ParamHelper.walkDownParamArray(
      method.getParameterList().getParameters(),
      new ParamHelper.ParamVisitor() {
        @Override
        public void visitNamedParameter(PyNamedParameter param, boolean first, boolean last) {
          builder.field(param, param.getName());
        }
      }
    );

    // TODO: detect expected return type from call site context: PY-1863
    builder.field(method.getStatementList(), "return None");
  }
}
