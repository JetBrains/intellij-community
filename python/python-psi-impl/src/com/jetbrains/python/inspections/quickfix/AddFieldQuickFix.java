// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections.quickfix;

import com.intellij.codeInsight.CodeInsightUtilCore;
import com.intellij.codeInsight.FileModificationService;
import com.intellij.codeInsight.template.TemplateBuilder;
import com.intellij.codeInsight.template.TemplateBuilderFactory;
import com.intellij.codeInspection.LocalQuickFix;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiTreeUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PythonTemplateRunner;
import com.jetbrains.python.PythonUiService;
import com.jetbrains.python.codeInsight.stdlib.PyStdlibTypeProvider;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyParameter;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyStatement;
import com.jetbrains.python.psi.PyStatementList;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyClassTypeImpl;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.refactoring.PyPsiRefactoringUtil;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

/**
 * Available on self.my_something when my_something is unresolved.
 */
public final class AddFieldQuickFix implements LocalQuickFix {
  private final String myInitializer;
  private final String myClassName;
  private final String myIdentifier;
  private final boolean replaceInitializer;

  public AddFieldQuickFix(final @NotNull String identifier, final @NotNull String initializer, final String className, boolean replace) {
    myIdentifier = identifier;
    myInitializer = initializer;
    myClassName = className;
    replaceInitializer = replace;
  }

  @Override
  public @NotNull String getName() {
    return PyPsiBundle.message("QFIX.add.field.to.class", myIdentifier, myClassName);
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("QFIX.NAME.add.field.to.class");
  }

  public static @NotNull PsiElement appendToMethod(PyFunction init, Function<? super String, ? extends PyStatement> callback) {
    // add this field as the last stmt of the constructor
    final PyStatementList statementList = init.getStatementList();
    // name of 'self' may be different for fancier styles
    String selfName = PyNames.CANONICAL_SELF;
    final PyParameter[] params = init.getParameterList().getParameters();
    if (params.length > 0) {
      selfName = params[0].getName();
    }
    final PyStatement newStmt = callback.apply(selfName);
    final PsiElement result = PyPsiRefactoringUtil.addElementToStatementList(newStmt, statementList, true);
    PyPsiUtils.removeRedundantPass(statementList);
    return result;
  }

  @Override
  public void applyFix(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
    // expect the descriptor to point to the unresolved identifier.
    final PsiElement element = descriptor.getPsiElement();
    final PyClassType type = getClassType(element);
    if (type == null) return;
    final PyClass cls = type.getPyClass();
    if (!FileModificationService.getInstance().preparePsiElementForWrite(cls)) return;

    WriteAction.run(() -> {
      PsiElement initStatement;
      if (!type.isDefinition()) {
        initStatement = addFieldToInit(project, cls, myIdentifier, new CreateFieldCallback(project, myIdentifier, myInitializer));
      }
      else {
        PyStatement field = PyElementGenerator.getInstance(project)
          .createFromText(LanguageLevel.getDefault(), PyStatement.class, myIdentifier + " = " + myInitializer);
        initStatement = PyPsiRefactoringUtil.addElementToStatementList(field, cls.getStatementList(), true);
      }
      if (initStatement != null) {
        showTemplateBuilder(initStatement, cls.getContainingFile());
        return;
      }
      // somehow we failed. tell about this
      PythonUiService.getInstance().showBalloonError(project, PyPsiBundle.message("QFIX.failed.to.add.field"));
    });
  }

  @Override
  public boolean startInWriteAction() {
    return false;
  }

  private static PyClassType getClassType(final @NotNull PsiElement element) {
    if (element instanceof PyQualifiedExpression) {
      final PyExpression qualifier = ((PyQualifiedExpression)element).getQualifier();
      if (qualifier == null) return null;
      final PyType type = TypeEvalContext.userInitiated(element.getProject(), element.getContainingFile()).getType(qualifier);
      return type instanceof PyClassType ? (PyClassType)type : null;
    }
    final PyClass aClass = PsiTreeUtil.getParentOfType(element, PyClass.class);
    return aClass != null ? new PyClassTypeImpl(aClass, false) : null;
  }

  private void showTemplateBuilder(PsiElement initStatement, final @NotNull PsiFile file) {
    initStatement = CodeInsightUtilCore.forcePsiPostprocessAndRestoreElement(initStatement);
    if (initStatement instanceof PyAssignmentStatement) {
      final TemplateBuilder builder = TemplateBuilderFactory.getInstance().createTemplateBuilder(initStatement);
      if (builder != null) {
        final PyExpression assignedValue = ((PyAssignmentStatement)initStatement).getAssignedValue();
        final PyExpression leftExpression = ((PyAssignmentStatement)initStatement).getLeftHandSideExpression();
        if (assignedValue != null && leftExpression != null) {
          if (replaceInitializer) {
            builder.replaceElement(assignedValue, myInitializer);
          }
          else {
            builder.replaceElement(leftExpression.getLastChild(), myIdentifier);
          }
          PythonTemplateRunner.runTemplate(file, builder);
        }
      }
    }
  }

  public static @Nullable PsiElement addFieldToInit(Project project,
                                                    PyClass cls,
                                                    String itemName,
                                                    Function<? super String, ? extends PyStatement> callback) {
    if (cls != null && itemName != null) {
      PyFunction init = cls.findMethodByName(PyNames.INIT, false, null);
      if (init != null) {
        return appendToMethod(init, callback);
      }
      else { // no init! boldly copy ancestor's.
        for (PyClass ancestor : cls.getAncestorClasses(null)) {
          init = ancestor.findMethodByName(PyNames.INIT, false, null);
          if (init != null) break;
        }
        PyFunction newInit = createInitMethod(project, cls, init);
        appendToMethod(newInit, callback);

        PyFunction[] meths = cls.getMethods();
        PyStatementList clsContent = cls.getStatementList();
        if (meths.length > 0) {
          newInit = (PyFunction)clsContent.addAfter(newInit, meths[0].getPrevSibling());
        }
        else {
          newInit = (PyFunction)PyPsiRefactoringUtil.addElementToStatementList(newInit, clsContent, true);
        }

        PythonUiService.getInstance()
          .showBalloonInfo(project, PyPsiBundle.message("QFIX.add.field.to.class.popup.content.added.init", cls.getName(), itemName));

        final PyStatementList statementList = newInit.getStatementList();
        final PyStatement[] statements = statementList.getStatements();
        return statements.length != 0 ? statements[0] : null;
      }
    }
    return null;
  }

  private static @NotNull PyFunction createInitMethod(Project project, PyClass cls, @Nullable PyFunction ancestorInit) {
    final PyClass ancestorInitClass = ancestorInit != null ? ancestorInit.getContainingClass() : null;
    if ((ancestorInitClass == null || PyUtil.isObjectClass(ancestorInitClass)) &&
        PyStdlibTypeProvider.isCustomEnum(cls, TypeEvalContext.userInitiated(project, cls.getContainingFile()))) {
      // The enum machinery passes the value of each member to __init__
      return PyElementGenerator.getInstance(project).createFromText(
        LanguageLevel.getDefault(), PyFunction.class, "def " + PyNames.INIT + "(self, *args):\n    pass", new int[]{0}
      );
    }
    // found it; copy its param list and make a call to it.
    @NonNls String paramList = ancestorInit != null ? ancestorInit.getParameterList().getText() : "(self)";

    @NonNls String functionText = "def " + PyNames.INIT + paramList + ":\n";
    if (ancestorInit == null) {
      functionText += "    pass";
    }
    else {
      final PyClass ancestorClass = ancestorInit.getContainingClass();
      if (ancestorClass != null && !PyUtil.isObjectClass(ancestorClass)) {
        @NonNls StringBuilder sb = new StringBuilder();
        PyParameter[] params = ancestorInit.getParameterList().getParameters();

        boolean seen = false;
        if (cls.isNewStyleClass(null)) {
          // form the super() call
          sb.append("super(");
          if (!LanguageLevel.forElement(cls).isPy3K()) {
            sb.append(cls.getName());

            // NOTE: assume that we have at least the first param
            String self_name = params[0].getName();
            sb.append(", ").append(self_name);
          }
          sb.append(").").append(PyNames.INIT).append("(");
        }
        else {
          sb.append(ancestorClass.getName());
          sb.append(".__init__(self");
          seen = true;
        }
        for (int i = 1; i < params.length; i += 1) {
          if (seen) {
            sb.append(", ");
          }
          else {
            seen = true;
          }
          sb.append(params[i].getName());
        }
        sb.append(")");
        functionText += "    " + sb;
      }
      else {
        functionText += "    pass";
      }
    }
    return PyElementGenerator.getInstance(project).createFromText(
      LanguageLevel.getDefault(), PyFunction.class, functionText,
      new int[]{0}
    );
  }

  private static final class CreateFieldCallback implements Function<String, PyStatement> {
    private final Project myProject;
    private final String myItemName;
    private final String myInitializer;

    private CreateFieldCallback(Project project, String itemName, String initializer) {
      myProject = project;
      myItemName = itemName;
      myInitializer = initializer;
    }

    @Override
    public PyStatement apply(String selfName) {
      return PyElementGenerator.getInstance(myProject)
        .createFromText(LanguageLevel.getDefault(), PyStatement.class, selfName + "." + myItemName + " = " + myInitializer);
    }
  }
}
