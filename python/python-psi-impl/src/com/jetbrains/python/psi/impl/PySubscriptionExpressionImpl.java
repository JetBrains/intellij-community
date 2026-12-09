// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.PsiReference;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PySliceItem;
import com.jetbrains.python.psi.PySubscriptionExpression;
import com.jetbrains.python.psi.impl.references.PyOperatorReference;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyCompositeType;
import com.jetbrains.python.psi.types.PyLiteralType;
import com.jetbrains.python.psi.types.PyPositionalVariadicType;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.PyTypedDictType;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.PyUnpackedTupleType;
import com.jetbrains.python.psi.types.PyUnsafeUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static com.jetbrains.python.psi.types.PyTypeUtilKt.isUnknown;


public class PySubscriptionExpressionImpl extends PyElementImpl implements PySubscriptionExpression {
  public PySubscriptionExpressionImpl(ASTNode astNode) {
    super(astNode);
  }

  @Override
  protected void acceptPyVisitor(final PyElementVisitor pyVisitor) {
    pyVisitor.visitPySubscriptionExpression(this);
  }

  @Override
  public @Nullable PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    final PyExpression indexExpression = getIndexExpression();
    if (indexExpression != null) {
      final PyType operandType = context.getType(getOperand());
      if (indexExpression instanceof PySliceItem) {
        if (operandType instanceof PyTupleType) {
          if (((PyTupleType)operandType).isHomogeneous()) {
            return operandType;
          }
          final PyClassType tupleType = PyBuiltinCache.getInstance(this).getTupleType();
          return tupleType != null ? tupleType : PyAnyType.getUnknown();
        }
      }
      else {
        if (operandType instanceof PyTupleType tupleType) {
          return getTupleItemType(tupleType, getIndexExpressionPossibleValues(indexExpression, context, Integer.class));
        }
        if (isUnionOfTuples(operandType)) {
          List<Integer> indexPossibleValues = getIndexExpressionPossibleValues(indexExpression, context, Integer.class);
          if (!indexPossibleValues.isEmpty()) {
            return PyTypeUtil.compositeMap(operandType, member ->
              member instanceof PyTupleType tuple ? getTupleItemType(tuple, indexPossibleValues) : member);
          }
        }
        if (operandType instanceof PyTypedDictType typedDictType) {
          return typedDictType.isDefinition()
                 ? parameterizeTypedDictDeclaration(typedDictType, context)
                 : getTypedDictSubscriptionType(typedDictType, indexExpression, context);
        }
        if (operandType instanceof PyClassType classType &&
            !(classType.isDefinition() && PyTypeUtil.hasMetaclassGetItem(classType.getPyClass(), context))) {
          PyType parameterizedType = Ref.deref(PyTypingTypeProvider.getType(this, context));
          if (parameterizedType instanceof PyClassType pyClassType && pyClassType.isParameterized()) {
            return pyClassType.toClass();
          }
        }
      }
    }
    return PyCallExpressionHelper.getCallType(this, context, key);
  }

  private static @Nullable PyType getTupleItemType(@NotNull PyTupleType tupleType, @NotNull List<Integer> indexPossibleValues) {
    List<PyType> elementTypes = tupleType.asUnpackedTupleType().getElementTypes();
    int variadicIndex = ContainerUtil.indexOf(elementTypes, elementType -> elementType instanceof PyPositionalVariadicType);
    boolean singleVariadic = variadicIndex >= 0 &&
                             ContainerUtil.lastIndexOf(elementTypes, elementType -> elementType instanceof PyPositionalVariadicType) == variadicIndex;
    List<@Nullable PyType> possibleTypes = ContainerUtil.map(indexPossibleValues, index -> {
      if (!tupleType.isHomogeneous() && singleVariadic) {
        return getVariadicTupleItemType(elementTypes, variadicIndex, index);
      }
      if (!tupleType.isHomogeneous() && index < 0) {
        index += tupleType.getElementCount();
      }
      return tupleType.getElementType(index);
    });
    return PyUnionType.unionOrUnknown(possibleTypes);
  }

  private static @Nullable PyType getVariadicTupleItemType(@NotNull List<PyType> elementTypes, int variadicIndex, int index) {
    int size = elementTypes.size();
    int suffixLength = size - variadicIndex - 1;
    if (index >= 0 && index < variadicIndex) return elementTypes.get(index);
    if (index < 0 && index >= -suffixLength) return elementTypes.get(size + index);

    PyType variadicType = elementTypes.get(variadicIndex);
    // An element of an unresolved `*Ts` is a single unknown value, not the pack itself
    PyType variadicItemType = variadicType instanceof PyUnpackedTupleType unpackedTupleType
                              ? unpackedTupleType.getElementTypes().getFirst()
                              : PyAnyType.getUnknown();
    if (index >= 0) {
      List<PyType> reachableSuffix = elementTypes.subList(variadicIndex + 1, (int)Math.min(size, index + 2L));
      return PyUnionType.unionOrUnknown(ContainerUtil.prepend(reachableSuffix, variadicItemType));
    }
    List<PyType> reachablePrefix = elementTypes.subList(Math.max(0, variadicIndex + index + suffixLength), variadicIndex);
    return PyUnionType.unionOrUnknown(ContainerUtil.append(reachablePrefix, variadicItemType));
  }

  /** A literal index into `tuple[str, A] | tuple[str, B]` takes each member, as `[1]` gives `A | B`, not every element of both. */
  private static boolean isUnionOfTuples(@Nullable PyType type) {
    return (type instanceof PyUnionType || type instanceof PyUnsafeUnionType) &&
           ContainerUtil.all(((PyCompositeType)type).getMembers(), member ->
             member instanceof PyTupleType tupleType && !tupleType.isDefinition());
  }

  /**
   * A TypedDict without type parameters cannot be parameterized, and the expression still denotes the class, so the declaration
   * type is returned rather than the `dict` class the generic fallback would answer with.
   */
  private @NotNull PyType parameterizeTypedDictDeclaration(@NotNull PyTypedDictType declarationType,
                                                           @NotNull TypeEvalContext context) {
    final PyType parameterizedType = Ref.deref(PyTypingTypeProvider.getType(this, context));
    if (parameterizedType instanceof PyTypedDictType typedDictType && typedDictType.isParameterized()) {
      return typedDictType.toClass();
    }
    return declarationType;
  }

  /** The extra items type is asked for only when a key is really missing: evaluating it costs as much as an item type. */
  private static @Nullable PyType getTypedDictSubscriptionType(@NotNull PyTypedDictType typedDictType,
                                                               @NotNull PyExpression indexExpression,
                                                               @NotNull TypeEvalContext context) {
    List<String> keys = getIndexExpressionPossibleValues(indexExpression, context, String.class);
    if (keys.isEmpty()) {
      if (typedDictType.isClosed() || !isStringIndex(indexExpression, context)) return PyAnyType.getUnknown();
      PyType extraItemsType = typedDictType.extraItemsType(context);
      if (extraItemsType == null || isUnknown(extraItemsType)) return PyAnyType.getUnknown();
      // Non-literal `str` key: the value can be any declared item or an explicitly typed extra item.
      List<PyType> types =
        new ArrayList<>(ContainerUtil.map(typedDictType.fields(context).values(), PyTypedDictType.FieldTypeAndTotality::getType));
      types.add(extraItemsType);
      return PyUnionType.union(types);
    }

    List<PyType> types = new ArrayList<>();
    for (String key : keys) {
      PyTypedDictType.FieldTypeAndTotality field = typedDictType.fields(context).get(key);
      if (field != null) {
        types.add(field.getType());
        continue;
      }
      PyType extraItemsType = typedDictType.isClosed() ? null : typedDictType.extraItemsType(context);
      types.add(extraItemsType != null ? extraItemsType : PyAnyType.getUnknown());
    }
    return PyUnionType.union(types);
  }

  @ApiStatus.Internal
  public static <T> @NotNull List<T> getIndexExpressionPossibleValues(@Nullable PyExpression indexExpression,
                                                                      @NotNull TypeEvalContext context,
                                                                      @NotNull Class<T> indexType) {
    if (indexExpression == null) {
      return List.of();
    }
    T indexExprValue = PyEvaluator.evaluate(indexExpression, indexType);
    if (indexExprValue != null) {
      return List.of(indexExprValue);
    }
    PyType type = context.getType(indexExpression);
    if (type == null) {
      return List.of();
    }
    List<T> result = new ArrayList<>();
    for (PyType subType : PyTypeUtil.toStream(type)) {
      if (!(subType instanceof PyLiteralType literalType)) {
        return List.of();
      }
      T val = extractValueFromLiteral(literalType, indexType);
      if (val == null) {
        return List.of();
      }
      result.add(val);
    }
    return result;
  }

  private static boolean isStringIndex(@Nullable PyExpression indexExpression, @NotNull TypeEvalContext context) {
    if (indexExpression == null) {
      return false;
    }
    PyType indexType = context.getType(indexExpression);
    if (indexType == null || isUnknown(indexType)) {
      return false;
    }
    PyType strType = PyBuiltinCache.getInstance(indexExpression).getStrType();
    return strType != null && PyTypeChecker.match(strType, indexType, context);
  }

  @SuppressWarnings("unchecked")
  private static <T> @Nullable T extractValueFromLiteral(@NotNull PyLiteralType literalType, @NotNull Class<T> indexType) {
    if ((indexType == Integer.class || indexType == int.class) && literalType.getIntValue() != null) {
      try {
        return (T)Integer.valueOf(literalType.getIntValue().intValueExact());
      }
      catch (ArithmeticException e) {
        // If BigInteger does not fit into int
        return null;
      }
    }
    if (indexType == String.class && literalType.getStringValue() != null) {
      return (T)literalType.getStringValue();
    }
    if ((indexType == Boolean.class || indexType == boolean.class) && literalType.getBoolValue() != null) {
      return (T)literalType.getBoolValue();
    }
    return null;
  }

  @Override
  public PsiReference getReference() {
    return getReference(PyResolveContext.defaultContext(TypeEvalContext.codeInsightFallback(getProject())));
  }

  @Override
  public @NotNull PsiPolyVariantReference getReference(@NotNull PyResolveContext context) {
    return new PyOperatorReference(this, context);
  }
}
