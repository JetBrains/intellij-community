// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl.blockEvaluator;

import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.util.QualifiedName;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyAugAssignmentStatement;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyExpressionStatement;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyIfPart;
import com.jetbrains.python.psi.PyIfStatement;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyReturnStatement;
import com.jetbrains.python.psi.PyStatementListContainer;
import com.jetbrains.python.psi.PySubscriptionExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTryExceptStatement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.PyWithStatement;
import com.jetbrains.python.psi.impl.PyEvaluator;
import com.jetbrains.python.psi.impl.PyPathEvaluator;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.pyi.PyiUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;


@ApiStatus.Internal
public class PyBlockEvaluator {
  private final @NotNull PyEvaluationResult myEvaluationResult = new PyEvaluationResult();
  private final @NotNull PyEvaluationContext myContext;
  private final Set<PyFile> myVisitedFiles;
  private final Set<String> myDeclarationsToTrack = new HashSet<>();
  private @Nullable String myCurrentFilePath;
  private Object myReturnValue;
  private boolean myEvaluateCollectionItems = true;
  /**
   * The depth of the visited branches that may not run, such as the branch of an {@code if} statement with an unknown condition.
   * In such a branch, an unknown value does not replace a known value.
   */
  private int myOptionalBranchDepth;
  /**
   * The names whose last value comes from a branch that may not run. A condition that reads such a name is unknown.
   */
  private final Set<String> myOptionalNames = new HashSet<>();

  /**
   * @param evaluationContext context, obtained via {@link #getContext()}. Pass it here to enable cache. See {@link PyEvaluationContext}
   *                          for more info
   * @see PyEvaluationContext
   */
  public PyBlockEvaluator(final @NotNull PyEvaluationContext evaluationContext) {
    this(new HashSet<>(), evaluationContext);
  }

  /**
   * Create evaluator with out of cache context
   */
  public PyBlockEvaluator() {
    this(new PyEvaluationContext());
  }

  private PyBlockEvaluator(final @NotNull Set<PyFile> visitedFiles, final @NotNull PyEvaluationContext evaluationContext) {
    myVisitedFiles = visitedFiles;
    myContext = evaluationContext;
  }

  public void trackDeclarations(String attrName) {
    myDeclarationsToTrack.add(attrName);
  }

  public void evaluate(PyElement element) {
    VirtualFile vFile = element.getContainingFile().getVirtualFile();
    myCurrentFilePath = vFile != null ? vFile.getPath() : null;
    if (myVisitedFiles.contains(element)) {
      return;
    }
    myVisitedFiles.add((PyFile)element.getContainingFile());
    PyElement statementContainer = element instanceof PyFunction ? ((PyFunction)element).getStatementList() : element;
    statementContainer.acceptChildren(new MyPyElementVisitor());
  }

  private void processExtendCall(PyCallExpression node, String nameBeingExtended) {
    PyExpression arg = node.getArguments()[0];

    Object value = myEvaluationResult.myNamespace.get(nameBeingExtended);
    if (value instanceof List) {
      Object argValue = prepareEvaluator().evaluate(arg);
      if (argValue != null) {
        myEvaluationResult.myNamespace.put(nameBeingExtended, prepareEvaluator().applyPlus(value, argValue));
      }
    }

    if (myDeclarationsToTrack.contains(nameBeingExtended)) {
      List<PyExpression> declarations = myEvaluationResult.myDeclarations.get(nameBeingExtended);
      if (declarations != null) {
        PyPsiUtils.sequenceToList(declarations, arg);
      }
    }
  }

  private void processUpdateCall(PyCallExpression node, String name) {
    Object value = myEvaluationResult.myNamespace.get(name);
    if (value instanceof Map) {
      Object argValue = prepareEvaluator().evaluate(node.getArguments()[0]);
      if (argValue instanceof Map) {
        ((Map)value).putAll((Map)argValue);
      }
    }
  }

  private boolean keepsKnownValue(@Nullable String name, @Nullable Object newValue) {
    return newValue == null && myOptionalBranchDepth > 0 && myEvaluationResult.myNamespace.get(name) != null;
  }

  private void setValue(@Nullable String name, @Nullable Object value) {
    myEvaluationResult.myNamespace.put(name, value);
    if (myOptionalBranchDepth > 0) {
      myOptionalNames.add(name);
    }
    else {
      myOptionalNames.remove(name);
    }
  }

  /**
   * A condition is unknown when it reads a name from {@link #myOptionalNames}.
   * It is also unknown when it reads TYPE_CHECKING, because PyEvaluator takes it as true, and it is false at runtime.
   */
  private boolean isUnknownCondition(@NotNull PyExpression condition) {
    return SyntaxTraverser.psiTraverser(condition).filter(PyReferenceExpression.class).find(
      reference -> PyEvaluator.isTypeCheckingExpression(reference) ||
                   !reference.isQualified() && myOptionalNames.contains(reference.getReferencedName())) != null;
  }

  private PyEvaluator prepareEvaluator() {
    PyEvaluator evaluator = createEvaluator();
    evaluator.setNamespace(myEvaluationResult.myNamespace);
    evaluator.setEvaluateCollectionItems(myEvaluateCollectionItems);
    return evaluator;
  }

  protected PyEvaluator createEvaluator() {
    return new PyPathEvaluator(myCurrentFilePath);
  }

  public Object getValue(String name) {
    return myEvaluationResult.myNamespace.get(name);
  }

  public @Nullable String getValueAsString(String name) {
    Object value = myEvaluationResult.myNamespace.get(name);
    return value instanceof String ? (String)value : null;
  }

  public @Nullable List getValueAsList(String name) {
    Object value = myEvaluationResult.myNamespace.get(name);
    return value instanceof List ? (List)value : null;
  }

  public @NotNull List<String> getValueAsStringList(String name) {
    Object value = myEvaluationResult.myNamespace.get(name);
    if (value instanceof List valueList) {
      for (Object o : valueList) {
        if (o != null && !(o instanceof String)) {
          return Collections.emptyList();
        }
      }
      return (List<String>)value;
    }
    if (value instanceof String) {
      return Collections.singletonList((String)value);
    }
    return Collections.emptyList();
  }

  public Set<PyFile> getVisitedFiles() {
    return myVisitedFiles;
  }


  public Object getReturnValue() {
    return myReturnValue;
  }

  public void setEvaluateCollectionItems(boolean evaluateCollectionItems) {
    myEvaluateCollectionItems = evaluateCollectionItems;
  }

  public @NotNull List<PyExpression> getDeclarations(final @NotNull String name) {
    return myEvaluationResult.getDeclarations(name);
  }

  /**
   * @return so-called context. You may pass it to any instance of {@link PyBlockEvaluator}
   * to make instances share their cache
   */
  public @NotNull PyEvaluationContext getContext() {
    return myContext;
  }

  private class MyPyElementVisitor extends PyElementVisitor {
    @Override
    public void visitPyAssignmentStatement(@NotNull PyAssignmentStatement node) {
      PyExpression expression = node.getLeftHandSideExpression();
      if (expression instanceof PyTargetExpression) {
        String name = expression.getName();
        PyExpression value = ((PyTargetExpression)expression).findAssignedValue();
        Object result = prepareEvaluator().evaluate(value);
        if (keepsKnownValue(name, result)) {
          return;
        }
        setValue(name, result);
        if (myDeclarationsToTrack.contains(name)) {
          List<PyExpression> declarations = new ArrayList<>();
          PyPsiUtils.sequenceToList(declarations, value);
          myEvaluationResult.myDeclarations.put(name, declarations);
        }
      }
      else if (expression instanceof PySubscriptionExpression) {
        PyExpression operand = ((PySubscriptionExpression)expression).getOperand();
        PyExpression indexExpression = ((PySubscriptionExpression)expression).getIndexExpression();
        if (operand instanceof PyReferenceExpression && ((PyReferenceExpression)operand).getQualifier() == null) {
          Object currentValue = myEvaluationResult.myNamespace.get(((PyReferenceExpression)operand).getReferencedName());
          if (currentValue instanceof Map) {
            Object mapKey = prepareEvaluator().evaluate(indexExpression);
            if (mapKey != null) {
              Object value = myEvaluateCollectionItems ? prepareEvaluator().evaluate(node.getAssignedValue()) : node.getAssignedValue();
              ((Map)currentValue).put(mapKey, value);
            }
          }
        }
      }
    }

    @Override
    public void visitPyAugAssignmentStatement(@NotNull PyAugAssignmentStatement node) {
      PyExpression target = node.getTarget();
      String name = target.getName();
      if (target instanceof PyReferenceExpression && !((PyReferenceExpression)target).isQualified() && name != null) {
        Object currentValue = myEvaluationResult.myNamespace.get(name);
        if (currentValue != null) {
          Object rhs = prepareEvaluator().evaluate(node.getValue());
          Object result = prepareEvaluator().applyPlus(currentValue, rhs);
          if (!keepsKnownValue(name, result)) {
            myEvaluationResult.myNamespace.put(name, result);
            // An augmented assignment outside an optional branch keeps an optional name, because the new value uses the old value.
            if (myOptionalBranchDepth > 0) {
              myOptionalNames.add(name);
            }
          }
        }
        if (myDeclarationsToTrack.contains(name)) {
          List<PyExpression> declarations = myEvaluationResult.myDeclarations.get(name);
          if (declarations != null) {
            PyPsiUtils.sequenceToList(declarations, node.getValue());
          }
        }
      }
    }

    @Override
    public void visitPyExpressionStatement(@NotNull PyExpressionStatement node) {
      node.getExpression().accept(this);
    }

    @Override
    public void visitPyCallExpression(@NotNull PyCallExpression node) {
      PyExpression callee = node.getCallee();
      if (callee instanceof PyReferenceExpression calleeRef) {
        PyExpression qualifier = calleeRef.getQualifier();
        if (qualifier instanceof PyReferenceExpression qualifierRef) {
          if (!qualifierRef.isQualified()) {
            if (PyNames.EXTEND.equals(calleeRef.getReferencedName()) && node.getArguments().length == 1) {
              processExtendCall(node, qualifierRef.getReferencedName());
            }
            else if (PyNames.UPDATE.equals(calleeRef.getReferencedName()) && node.getArguments().length == 1) {
              processUpdateCall(node, qualifierRef.getReferencedName());
            }
          }
        }
      }
    }

    @Override
    public void visitPyFromImportStatement(final @NotNull PyFromImportStatement node) {
      if (node.isFromFuture()) return;
      final PsiElement source = PyUtil.turnDirIntoInit(node.resolveImportSource());
      // A stub has no runtime values, and its evaluation loads the tree of each stub that it imports.
      if (source instanceof PyFile pyFile && !PyiUtil.isInsideStub(pyFile)) {
        PyEvaluationResult newlyEvaluatedResult = myContext.getCachedResult(pyFile);

        if (newlyEvaluatedResult == null) {
          final PyBlockEvaluator importEvaluator = new PyBlockEvaluator(myVisitedFiles, myContext);
          importEvaluator.myDeclarationsToTrack.addAll(myDeclarationsToTrack);
          importEvaluator.evaluate(pyFile);
          newlyEvaluatedResult = importEvaluator.myEvaluationResult;
          myContext.cache(pyFile, newlyEvaluatedResult);
        }

        if (node.isStarImport()) {
          // TODO honor __all__ here
          Set<String> keptNames = new HashSet<>();
          newlyEvaluatedResult.myNamespace.forEach((name, value) -> {
            if (keepsKnownValue(name, value)) {
              keptNames.add(name);
            }
            else {
              setValue(name, value);
            }
          });
          newlyEvaluatedResult.myDeclarations.forEach((name, declarations) -> {
            if (!keptNames.contains(name)) {
              myEvaluationResult.myDeclarations.put(name, declarations);
            }
          });
        }
        else {
          for (final PyImportElement element : node.getImportElements()) {
            final String nameOfVarInOurModule = element.getVisibleName();
            final QualifiedName nameOfVarInExternalModule = element.getImportedQName();
            if ((nameOfVarInOurModule == null) || (nameOfVarInExternalModule == null)) {
              continue;
            }

            final Object value = newlyEvaluatedResult.myNamespace.get(nameOfVarInExternalModule.toString());
            if (keepsKnownValue(nameOfVarInOurModule, value)) {
              continue;
            }
            setValue(nameOfVarInOurModule, value);
            final List<PyExpression> declarations = newlyEvaluatedResult.getDeclarations(nameOfVarInOurModule);
            if (myEvaluationResult.myDeclarations.containsKey(nameOfVarInOurModule)) {
              myEvaluationResult.myDeclarations.get(nameOfVarInOurModule).addAll(declarations);
            }
            else {
              myEvaluationResult.myDeclarations.put(nameOfVarInOurModule, declarations);
            }
          }
        }
      }
    }

    @Override
    public void visitPyIfStatement(@NotNull PyIfStatement node) {
      List<PyIfPart> conditionalParts = new ArrayList<>();
      conditionalParts.add(node.getIfPart());
      Collections.addAll(conditionalParts, node.getElifParts());
      // The program reaches a condition only when no earlier branch ran.
      // Thus the evaluator evaluates the conditions before it visits any branch.
      List<PyIfPart> unknownParts = new ArrayList<>();
      PyStatementListContainer selected = node.getElsePart();
      for (PyIfPart part : conditionalParts) {
        Boolean condition = evaluateCondition(part.getCondition());
        if (Boolean.TRUE.equals(condition)) {
          selected = part;
          break;
        }
        if (condition == null) {
          unknownParts.add(part);
        }
      }
      // A branch with an unknown condition may run, and then the selected branch does not run.
      for (PyIfPart part : unknownParts) {
        visitBranch(part, true);
      }
      visitBranch(selected, !unknownParts.isEmpty());
    }

    @Override
    public void visitPyTryExceptStatement(@NotNull PyTryExceptStatement node) {
      // An except part runs only after an error, so the evaluator skips it.
      visitStatementList(node.getTryPart());
      visitStatementList(node.getElsePart());
      visitStatementList(node.getFinallyPart());
    }

    @Override
    public void visitPyWithStatement(@NotNull PyWithStatement node) {
      visitStatementList(node);
    }

    private @Nullable Boolean evaluateCondition(@Nullable PyExpression condition) {
      if (condition == null || isUnknownCondition(condition)) {
        return null;
      }
      return prepareEvaluator().evaluateTruthiness(condition);
    }

    private void visitBranch(@Nullable PyStatementListContainer container, boolean optional) {
      if (optional) {
        myOptionalBranchDepth++;
      }
      try {
        visitStatementList(container);
      }
      finally {
        if (optional) {
          myOptionalBranchDepth--;
        }
      }
    }

    private void visitStatementList(@Nullable PyStatementListContainer container) {
      if (container != null) {
        container.getStatementList().acceptChildren(this);
      }
    }

    @Override
    public void visitPyReturnStatement(@NotNull PyReturnStatement node) {
      // Only one return statement runs, so a return in an optional branch does not replace a known return value.
      if (myOptionalBranchDepth > 0 && myReturnValue != null) {
        return;
      }
      myReturnValue = prepareEvaluator().evaluate(node.getExpression());
    }
  }
}
