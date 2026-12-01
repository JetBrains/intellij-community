// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.psi.impl;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.ThreeState;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyTokenTypes;
import com.jetbrains.python.psi.PyBinaryExpression;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.impl.references.PyOperatorReference;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyStructuralType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.PyUnsafeUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static com.jetbrains.python.ast.PyAstBinaryExpression.getChainedComparisonAwareLeftExpression;
import static com.jetbrains.python.psi.types.PyTypeUtilKt.isUnknown;


public class PyBinaryExpressionImpl extends PyElementImpl implements PyBinaryExpression {

  public PyBinaryExpressionImpl(ASTNode astNode) {
    super(astNode);
  }

  @Override
  protected void acceptPyVisitor(PyElementVisitor pyVisitor) {
    pyVisitor.visitPyBinaryExpression(this);
  }

  @Override
  public void deleteChildInternal(@NotNull ASTNode child) {
    PyExpression left = getLeftExpression();
    PyExpression right = getRightExpression();
    if (left == child.getPsi() && right != null) {
      replace(right);
    }
    else if (right == child.getPsi() && left != null) {
      replace(left);
    }
    else {
      throw new IncorrectOperationException("Element " + child.getPsi() + " is neither left expression or right expression");
    }
  }

  @Override
  public @NotNull PsiPolyVariantReference getReference() {
    return getReference(PyResolveContext.defaultContext(TypeEvalContext.codeInsightFallback(getProject())));
  }

  @Override
  public @NotNull PsiPolyVariantReference getReference(@NotNull PyResolveContext context) {
    return new PyOperatorReference(this, context);
  }

  @Override
  public @Nullable PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    if (isOperator(PyNames.AND) || isOperator(PyNames.OR)) {
      final PyExpression left = getLeftExpression();
      final PyType leftType = left != null ? context.getType(left) : PyAnyType.getUnknown();
      final PyExpression right = getRightExpression();
      final PyType rightType = right != null ? context.getType(right) : PyAnyType.getUnknown();
      if (left == null && right == null) {
        return PyAnyType.getUnknown();
      }
      return getShortCircuitType(left, leftType, rightType, isOperator(PyNames.OR), context);
    }
    var pairType = getOperationType(context, key);
    if (isChainedComparison()) {
      // `a < b < c` evaluates as `a < b and b < c`, so the chain before the last pair is the left operand of an `and`.
      var chain = getLeftExpression();
      return getShortCircuitType(chain, context.getType(chain), pairType, false, context);
    }
    return pairType;
  }

  private @Nullable PyType getOperationType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    final String referencedName = getReferencedName();
    if (PyNames.CONTAINS.equals(referencedName) || getOperator() == PyTokenTypes.IS_KEYWORD) {
      final PyClassType boolType = PyBuiltinCache.getInstance(this).getBoolType();
      return boolType != null ? boolType : PyAnyType.getUnknown();
    }
    PyType callResultType = PyCallExpressionHelper.getCallType(this, context, key);
    if (callResultType instanceof PyAnyType.Any) return callResultType;
    if (isUnknown(callResultType)) {
      if (referencedName != null && PyNames.COMPARISON_OPERATORS.contains(referencedName)) {
        // it was not an explicit `Any`, so we form an unsafe union of `Unknown` and `bool`
        final PyClassType boolType = PyBuiltinCache.getInstance(this).getBoolType();
        return PyUnsafeUnionType.unsafeUnion(callResultType, boolType != null ? boolType : PyAnyType.getUnknown());
      }
      return callResultType;
    }
    var leftOperand = (PyExpression)getChainedComparisonAwareLeftExpression(this);
    boolean bothOperandsAreKnown = operandIsKnown(leftOperand, context) && operandIsKnown(getRightExpression(), context);
    // TODO requires weak union. See PyTypeCheckerInspectionTest#testBinaryExpressionWithUnknownOperand
    return bothOperandsAreKnown ? callResultType : PyUnionType.createWeakType(callResultType);
  }

  private static @Nullable PyType getShortCircuitType(@Nullable PyExpression left,
                                                      @Nullable PyType leftType,
                                                      @Nullable PyType rightType,
                                                      boolean isOr,
                                                      @NotNull TypeEvalContext context) {
    // `a or b` evaluates to `a` when `a` is truthy and to `b` otherwise.
    // `a and b` evaluates to `a` when `a` is falsy and to `b` otherwise.
    // So `a` contributes only the part of its type with the relevant truthiness (excluding e.g. `None`,
    // `Literal[False]` or a class whose `__bool__` is `Literal[False]`), and `b` contributes only when it can be reached.
    final ThreeState leftTruthiness = PyTypeUtil.getTypeTruthiness(leftType, left, context);
    final Ref<PyType> leftContribution = PyTypeUtil.narrowTypeByTruthiness(leftType, isOr, left, context);
    final boolean rightReachable = isOr ? leftTruthiness != ThreeState.YES : leftTruthiness != ThreeState.NO;
    if (leftContribution == null) {
      // `a` never yields its own value as the result (e.g. an always-falsy `a` in `a or b`).
      return rightType != null ? rightType : PyAnyType.getUnknown();
    }
    if (!rightReachable) {
      // `b` is never evaluated (e.g. an always-truthy `a` in `a or b`).
      return leftContribution.get();
    }
    return PyTypeUtil.dropLiteralsOfMemberClasses(PyUnionType.unionOrUnknown(leftContribution.get(), rightType));
  }

  private boolean isChainedComparison() {
    return getChainedComparisonAwareLeftExpression(this) != getLeftExpression();
  }

  @Override
  public PyExpression getLeftExpression() {
    return PyBinaryExpression.super.getLeftExpression();
  }

  @Override
  public @Nullable PyExpression getRightExpression() {
    return PyBinaryExpression.super.getRightExpression();
  }

  @Override
  public @Nullable PyExpression getQualifier() {
    return PyBinaryExpression.super.getQualifier();
  }

  private static boolean operandIsKnown(@Nullable PyExpression operand, @NotNull TypeEvalContext context) {
    if (operand == null) return false;

    final PyType operandType = context.getType(operand);
    if (operandType instanceof PyStructuralType || PyTypeChecker.isUnknown(operandType, context)) return false;

    return true;
  }
}
