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
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PyTokenTypes;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyArgumentList;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyKeywordArgument;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyPrefixExpression;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.impl.ParamHelper;
import com.jetbrains.python.psi.impl.PyFunctionBuilder;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyClassTypeImpl;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.refactoring.PyPsiRefactoringUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Adds a method foo to class X if X.foo() is unresolved.
 */
@ApiStatus.Internal
public class AddMethodQuickFix extends ModCommandQuickFix {

  private final String myClassName;
  private final boolean myReplaceUsage;
  private final String myIdentifier;

  public AddMethodQuickFix(String identifier, String className,
                           boolean replaceUsage) {
    myIdentifier = identifier;
    myClassName = className;
    myReplaceUsage = replaceUsage;
  }

  @Override
  public @NotNull String getName() {
    return PyPsiBundle.message("QFIX.add.method.to.class", myIdentifier, myClassName);
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("QFIX.NAME.add.method.to.class");
  }

  @Override
  public @NotNull ModCommand perform(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
    // there can be no name clash, else the name would have resolved, and it hasn't.
    final PsiElement problemElement = descriptor.getPsiElement();
    final PyClassType type = problemElement != null ? getClassType(problemElement) : null;
    if (type == null) return ModCommand.nop();
    final PyClass cls = type.getPyClass();
    boolean callByClass = type.isDefinition();
    // try to at least match parameter count
    // TODO: get parameter style from code style
    PyFunctionBuilder builder = new PyFunctionBuilder(myIdentifier, cls);
    PsiElement pe = problemElement.getParent();
    String decoratorName = null; // set to non-null to add a decorator
    PyExpression[] args = PyExpression.EMPTY_ARRAY;
    if (pe instanceof PyCallExpression callExpression) {
      PyArgumentList arglist = callExpression.getArgumentList();
      if (arglist == null) return ModCommand.nop();
      args = arglist.getArguments();
      if (callExpression.getParent() instanceof PyPrefixExpression prefixExpression &&
          prefixExpression.getOperator() == PyTokenTypes.AWAIT_KEYWORD) {
        builder.makeAsync();
      }
    }
    boolean madeInstance = false;
    if (callByClass) {
      if (args.length > 0) {
        final TypeEvalContext context = TypeEvalContext.userInitiated(cls.getProject(), cls.getContainingFile());
        final PyType firstArgType = context.getType(args[0]);
        if (firstArgType instanceof PyClassType && ((PyClassType)firstArgType).getPyClass().isSubclass(cls, context)) {
          // class, first arg ok: instance method
          builder.parameter("self"); // NOTE: might use a name other than 'self', according to code style.
          madeInstance = true;
        }
      }
      if (!madeInstance) { // class, first arg absent or of different type: classmethod
        builder.parameter("cls"); // NOTE: might use a name other than 'cls', according to code style.
        decoratorName = PyNames.CLASSMETHOD;
      }
    }
    else { // instance method
      builder.parameter("self"); // NOTE: might use a name other than 'self', according to code style.
    }
    boolean skipFirst = callByClass && madeInstance; // ClassFoo.meth(foo_instance)
    for (PyExpression arg : args) {
      if (skipFirst) {
        skipFirst = false;
        continue;
      }
      if (arg instanceof PyKeywordArgument) { // foo(bar) -> def foo(self, bar_1)
        builder.parameter(((PyKeywordArgument)arg).getKeyword());
      }
      else if (arg instanceof PyReferenceExpression refex) {
        builder.parameter(refex.getReferencedName());
      }
      else { // use a boring name
        builder.parameter("param");
      }
    }
    final String decorator = decoratorName;
    return ModCommand.psiUpdate(cls, (writableCls, updater) -> {
      try {
        PyFunction method = builder.buildFunction();
        if (decorator != null) {
          PyElementGenerator generator = PyElementGenerator.getInstance(project);
          PyDecoratorList decoratorList = generator
            .createFromText(LanguageLevel.getDefault(), PyDecoratorList.class, "@" + decorator + "\ndef foo(): pass", new int[]{0, 0});
          method.addBefore(decoratorList, method.getFirstChild()); // in the very beginning
        }

        method = (PyFunction)PyPsiRefactoringUtil.addElementToStatementList(method, writableCls.getStatementList(),
                                                                             PyNames.INIT.equals(method.getName()));
        if (myReplaceUsage) {
          startTemplate(method, updater);
        }
      }
      catch (IncorrectOperationException ignored) {
        updater.cancel(PyPsiBundle.message("QFIX.failed.to.add.method"));
      }
    });
  }

  private static PyClassType getClassType(final @NotNull PsiElement problemElement) {
    if ((problemElement instanceof PyQualifiedExpression)) {
      final PyExpression qualifier = ((PyQualifiedExpression)problemElement).getQualifier();
      if (qualifier == null) return null;
      final PyType type = TypeEvalContext.userInitiated(problemElement.getProject(), problemElement.getContainingFile()).getType(qualifier);
      return type instanceof PyClassType ? (PyClassType)type : null;
    }
    final PyClass pyClass = PsiTreeUtil.getParentOfType(problemElement, PyClass.class);
    return pyClass != null ? new PyClassTypeImpl(pyClass, false) : null;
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

    builder.field(method.getStatementList(), PyNames.PASS);
  }
}
