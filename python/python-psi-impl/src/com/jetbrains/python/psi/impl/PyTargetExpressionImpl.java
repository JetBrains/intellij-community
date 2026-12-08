// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl;

import com.intellij.lang.ASTNode;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.stubs.IStubElementType;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.ui.IconManager;
import com.intellij.util.ArrayUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyElementTypes;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.codeInsight.dataflow.scope.Scope;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.documentation.docstrings.DocStringUtil;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyAssignmentExpression;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyBoolLiteralExpression;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyComprehensionElement;
import com.jetbrains.python.psi.PyComprehensionForComponent;
import com.jetbrains.python.psi.PyDocStringOwner;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExceptPart;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyForPart;
import com.jetbrains.python.psi.PyForStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyGlobalStatement;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyListLiteralExpression;
import com.jetbrains.python.psi.PyNonlocalStatement;
import com.jetbrains.python.psi.PyNumericLiteralExpression;
import com.jetbrains.python.psi.PyParenthesizedExpression;
import com.jetbrains.python.psi.PyPattern;
import com.jetbrains.python.psi.PyPlainStringElement;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PySequenceExpression;
import com.jetbrains.python.psi.PyStarExpression;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTupleExpression;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.PyWithItem;
import com.jetbrains.python.psi.PyWithStatement;
import com.jetbrains.python.psi.StructuredDocString;
import com.jetbrains.python.psi.impl.references.PyQualifiedReference;
import com.jetbrains.python.psi.impl.references.PyTargetReference;
import com.jetbrains.python.psi.impl.stubs.CustomTargetExpressionStub;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.PyResolveUtil;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.resolve.RatedResolveResult;
import com.jetbrains.python.psi.stubs.PyAnnotationOwnerStub;
import com.jetbrains.python.psi.stubs.PyClassStub;
import com.jetbrains.python.psi.stubs.PyFunctionStub;
import com.jetbrains.python.psi.stubs.PyLiteralKind;
import com.jetbrains.python.psi.stubs.PyTargetExpressionStub;
import com.jetbrains.python.psi.types.PyABCUtil;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyClassTypeImpl;
import com.jetbrains.python.psi.types.PyCollectionTypeImpl;
import com.jetbrains.python.psi.types.PyLegacyDocstringTypeParser;
import com.jetbrains.python.psi.types.PyLiteralType;
import com.jetbrains.python.psi.types.PyNamedTupleType;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.PyTypeMember;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import static com.jetbrains.python.psi.types.PyTypeUtilKt.isUnknown;


public class PyTargetExpressionImpl extends PyBaseElementImpl<PyTargetExpressionStub> implements PyTargetExpression {
  private volatile @Nullable QualifiedName myQualifiedName;

  public PyTargetExpressionImpl(ASTNode astNode) {
    super(astNode);
  }

  public PyTargetExpressionImpl(final PyTargetExpressionStub stub) {
    super(stub, PyElementTypes.TARGET_EXPRESSION);
  }

  public PyTargetExpressionImpl(final PyTargetExpressionStub stub, IElementType nodeType) {
    super(stub, nodeType);
  }

  /** @deprecated use {@link #PyTargetExpressionImpl(PyTargetExpressionStub, IElementType)}. */
  @Deprecated(forRemoval = true)
  public PyTargetExpressionImpl(final PyTargetExpressionStub stub, IStubElementType<?, ?> nodeType) {
    this(stub, (IElementType)nodeType);
  }

  @Override
  protected void acceptPyVisitor(PyElementVisitor pyVisitor) {
    pyVisitor.visitPyTargetExpression(this);
  }

  @Override
  public int getTextOffset() {
    return PyTargetExpression.super.getTextOffset();
  }

  @Override
  public @Nullable String getName() {
    final PyTargetExpressionStub stub = getStub();
    if (stub != null) {
      return stub.getName();
    }
    return PyTargetExpression.super.getName();
  }

  @Override
  public PsiElement setName(@NotNull String name) throws IncorrectOperationException {
    final ASTNode oldNameElement = getNameElement();
    if (oldNameElement != null) {
      final ASTNode nameElement = PyUtil.createNewName(this, name);
      getNode().replaceChild(oldNameElement, nameElement);
    }
    return this;
  }

  @Override
  public @Nullable PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    if (PyNames.ALL.equals(getName())) {
      // no type for __all__, to avoid unresolved reference errors for expressions where a qualifier is a name
      // imported via __all__
      return PyAnyType.getUnknown();
    }
    final Ref<PyType> pyType = PyReferenceExpressionImpl.getReferenceTypeFromProviders(this, context, null);
    if (pyType != null) {
      return pyType.get();
    }
    PyType type = getTypeFromDocString();
    if (type != null) {
      return type;
    }
    if (!context.maySwitchToAST(this)) {
      PyLiteralKind literalKind = getAssignedLiteralKind(this);
      if (literalKind != null) {
        if (PyLiteralType.inferLiteralTypeForLiteralExpressions()) {
          final String literalValue = getAssignedLiteralValue(this);
          if (literalValue != null) {
            final PyType literalType = PyLiteralType.fromLiteralKind(this, literalKind, literalValue);
            if (literalType != null) {
              // As with the AST, a class attribute that is not Final has the declared type of an ancestor or the class of its literal
              if (ScopeUtil.getScopeOwner(this) instanceof PyClass && !PyTypingTypeProvider.isFinal(this, context)) {
                final PyType inheritedDeclaredType = getInheritedDeclaredAttributeType(context);
                return inheritedDeclaredType != null ? inheritedDeclaredType : PyLiteralType.upcastLiteralToClass(literalType);
              }
              return literalType;
            }
          }
        }
        return PyUtil.convertToType(literalKind, PyBuiltinCache.getInstance(this));
      }

      final List<PyType> types = new ArrayList<>();
      final QualifiedName qName = getAssignedQName();
      if (qName != null && qName.getComponentCount() != 0) {
        final ScopeOwner owner = ScopeUtil.getScopeOwner(this);
        if (owner != null) {
          final List<RatedResolveResult> results = PyResolveUtil.resolveQualifiedNameInScopeNew(qName, owner, context);
          for (RatedResolveResult result : results) {
            if (result instanceof PyTypeMember typeMember) {
              types.add(typeMember.getType());
            }
            else if (result.getElement() instanceof PyTypedElement element) {
              types.add(context.getType(element));
            }
          }
        }
      }
      return PyUnionType.unionOrUnknown(types);
    }
    type = getTypeFromComment(this);
    if (type != null) {
      return type;
    }
    final PsiElement parent = PsiTreeUtil.skipParentsOfType(this, PyParenthesizedExpression.class);
    if (parent instanceof PyAssignmentStatement assignmentStatement) {
      final PyExpression assignedValue = assignmentStatement.getAssignedValue();
      if (assignedValue != null) {
        if (PyTypingTypeProvider.isFinal(this, context)) {
          PyType literalType = PyLiteralType.getLiteralType(assignedValue, context);
          if (literalType != null) {
            return literalType;
          }
        }
        final PyType inheritedDeclaredType = getInheritedDeclaredAttributeType(context);
        if (inheritedDeclaredType != null) {
          return inheritedDeclaredType;
        }
        var resultType = assignedValue.getType(context);
        if (ScopeUtil.getScopeOwner(this) instanceof PyClass) {
          return PyLiteralType.upcastLiteralToClass(resultType);
        }
        return resultType;
      }
      return PyAnyType.getUnknown();
    }
    PsiElement containingSeq = parent instanceof PyStarExpression
                               ? PsiTreeUtil.skipParentsOfType(parent, PyParenthesizedExpression.class)
                               : parent;
    if (containingSeq instanceof PyTupleExpression || containingSeq instanceof PyListLiteralExpression) {
      PsiElement nextParent =
        PsiTreeUtil.skipParentsOfType(containingSeq, PyParenthesizedExpression.class, PyTupleExpression.class, PyListLiteralExpression.class);
      if (nextParent instanceof PyAssignmentStatement assignment) {
        final PyExpression value = assignment.getAssignedValue();
        final PyExpression lhs = assignment.getLeftHandSideExpression();
        final PySequenceExpression targetTupleOrList = PsiTreeUtil.findChildOfType(lhs, PySequenceExpression.class, false);
        if (value != null && (targetTupleOrList instanceof PyTupleExpression || targetTupleOrList instanceof PyListLiteralExpression)) {
          PyType assignedType = PyUnionType.toNonWeakType(context.getType(value));
          if (assignedType != null) {
            PyType positionalItemType = getTargetTypeFromIterableUnpacking(this, targetTupleOrList, value, assignedType, context);
            if (positionalItemType != null) {
              return positionalItemType;
            }
          }
        }
      }
      // `with cm as (a, b)` unpacks the value of `__enter__` or `__aenter__`
      if (nextParent instanceof PyWithItem withItem &&
          PyPsiUtils.flattenParens(withItem.getTarget()) instanceof PySequenceExpression target &&
          (target instanceof PyTupleExpression || target instanceof PyListLiteralExpression)) {
        var enterType = getWithItemVariableType(withItem, context);
        if (enterType != null) {
          var positionalItemType = getTargetTypeFromIterableUnpacking(this, target, null, enterType, context);
          if (positionalItemType != null) {
            return positionalItemType;
          }
        }
      }
    }
    if (parent instanceof PyWithItem withItem) {
      return getWithItemVariableType(withItem, context);
    }
    if (parent instanceof PyPattern pattern) {
      return context.getType(pattern);
    }
    if (parent instanceof PyAssignmentExpression) {
      final PyExpression assignedValue = ((PyAssignmentExpression)parent).getAssignedValue();
      return assignedValue == null ? PyAnyType.getUnknown() : context.getType(assignedValue);
    }
    if (parent instanceof PyImportElement importElement) {
      final PyReferenceExpression importedRef = importElement.getImportReferenceExpression();
      return importedRef == null ? null : context.getType(importedRef);
    }
    if (parent instanceof PyGlobalStatement || parent instanceof PyNonlocalStatement) {
      PyResolveContext resolveContext = PyResolveContext.defaultContext(context);
      List<PyType> collect = StreamEx.of(getReference(resolveContext).multiResolve(false))
        .map(ResolveResult::getElement)
        .filter(e -> e != this)
        .select(PyTypedElement.class)
        .map(context::getType)
        .toList();

      return PyUnionType.unionOrUnknown(collect);
    }
    if (parent instanceof PyExceptPart && ((PyExceptPart)parent).isStar() &&
        LanguageLevel.forElement(this).isAtLeast(LanguageLevel.PYTHON311)) {
      return PyClassTypeImpl.createTypeByQName(this, "ExceptionGroup", false);
    }
    PyType iterType = getTypeFromIteration(context);
    if (iterType != null) {
      return iterType;
    }
    PyType excType = getTypeFromExcept(context);
    if (excType != null) {
      return excType;
    }
    return PyAnyType.getUnknown();
  }

  /**
   * Returns the declared type of an annotated attribute with the same name in an ancestor class.
   * An unannotated class or instance attribute that overrides such an attribute keeps this type.
   * Returns {@code null} for an annotated target, for a target that is not an attribute, and when no such ancestor attribute exists.
   */
  @ApiStatus.Internal
  public @Nullable PyType getInheritedDeclaredAttributeType(@NotNull TypeEvalContext context) {
    if (getAnnotationValue() != null || getTypeCommentAnnotation() != null) return null;
    if (!PyUtil.isAttribute(this)) return null;
    final String name = getName();
    if (name == null) return null;
    final PyClass containingClass = getContainingClass();
    if (containingClass == null) return null;
    for (PyClass ancestor : containingClass.getAncestorClasses(context)) {
      final PyTargetExpression inherited = ancestor.findClassAttribute(name, false, context);
      if (inherited == null || inherited == this) continue;
      if (inherited.getAnnotationValue() != null || inherited.getTypeCommentAnnotation() != null) {
        return context.getType(inherited);
      }
    }
    return null;
  }

  /**
   * Computes the type of {@code target} when the sequence {@code topmostContainingTupleOrList} is unpacked from an
   * iterable of type {@code assignedType} (e.g. {@code [a, b] = value}, {@code for a, b in value}).
   * <p>
   * Mutually recursive with {@link PyTypeChecker#getTargetTypeFromTupleAssignment}: fixed-length (heterogeneous) tuple
   * items are distributed positionally by that method, which delegates each nested target back here so that a nested
   * homogeneous iterable (e.g. a {@code list} inside a {@code tuple}) is unpacked correctly.
   */
  @ApiStatus.Internal
  public static @Nullable PyType getTargetTypeFromIterableUnpacking(@NotNull PyExpression target,
                                                                    @NotNull PySequenceExpression topmostContainingTupleOrList,
                                                                    @Nullable PyExpression assignedIterable, @NotNull PyType assignedType,
                                                                    @NotNull TypeEvalContext context) {
    if (assignedType instanceof PyTupleType tupleType) {
      return PyTypeChecker.getTargetTypeFromTupleAssignment(target, topmostContainingTupleOrList, tupleType, context);
    }
    else if (assignedType instanceof PyClassLikeType classLikeType) {
      PyNamedTupleType namedTupleType = ContainerUtil.findInstance(classLikeType.getAncestorTypes(context), PyNamedTupleType.class);
      if (namedTupleType != null) {
        return PyTypeChecker.getTargetTypeFromTupleAssignment(target, topmostContainingTupleOrList, namedTupleType, context);
      }
      else {
        final PyType iterationType = assignedIterable != null
                                     ? getIterationType(assignedType, assignedIterable, false, context)
                                     : getIterationType(assignedType, context);
        if (iterationType == null) {
          return null;
        }
        PyExpression[] elements = topmostContainingTupleOrList.getElements();
        if (ArrayUtil.contains(target, elements)) {
          return iterationType;
        }

        for (PyExpression element : elements) {
          // A starred target collects a homogeneous list of the element type regardless of its
          // position (e.g. `head, *tail = xs` or `first, *middle, last = xs`).
          if (element instanceof PyStarExpression starExpression && PyPsiUtils.flattenParens(starExpression.getExpression()) == target) {
            return createHomogeneousListType(target, iterationType);
          }
          if (PyPsiUtils.flattenParens(element) instanceof PySequenceExpression sequenceExpression
              && sequenceExpression.getTextRange().contains(target.getTextRange())) {
            PyType foundType = getTargetTypeFromIterableUnpacking(target, sequenceExpression, null, iterationType, context);
            if (foundType != null) {
              return foundType;
            }
          }
        }
      }
    }
    return PyAnyType.getUnknown();
  }

  private static @Nullable PyType createHomogeneousListType(@NotNull PsiElement anchor, @NotNull PyType elementType) {
    PyClass listClass = PyBuiltinCache.getInstance(anchor).getClass("list");
    if (listClass == null) {
      return PyAnyType.getUnknown();
    }
    return new PyCollectionTypeImpl(listClass, false, Collections.singletonList(PyLiteralType.upcastLiteralToClass(elementType)));
  }

  @Override
  public @Nullable String getAnnotationValue() {
    final PyAnnotationOwnerStub stub = getStub();
    if (stub != null) {
      return stub.getAnnotation();
    }
    return PyTargetExpression.super.getAnnotationValue();
  }

  private static @Nullable PyType getWithItemVariableType(@NotNull PyWithItem item, @NotNull TypeEvalContext context) {
    final PyExpression withExpression = item.getExpression();
    final PyType withType = context.getType(withExpression);
    final PyWithStatement withStatement = PsiTreeUtil.getParentOfType(item, PyWithStatement.class);
    final boolean isAsync = withStatement != null && withStatement.isAsync();

    return PyTypeUtil
      .toStream(withType)
      .select(PyClassType.class)
      .map(t -> getEnterTypeFromPyClass(t, isAsync, context))
      .collect(PyTypeUtil.toUnion(withType));
  }

  private static @Nullable PyType getEnterTypeFromPyClass(@NotNull PyClassType withType,
                                                          boolean isAsync,
                                                          @NotNull TypeEvalContext context) {
    final String enterName = isAsync ? PyNames.AENTER : PyNames.ENTER;
    final Ref<PyType> enterCallType = PyCallExpressionHelper.getSpecialMethodCallType(withType, enterName, List.of(), context);
    if (enterCallType != null) {
      final PyType enterType = enterCallType.get();
      if (!isUnknown(enterType)) {
        return isAsync ? Ref.deref(PyTypingTypeProvider.coroutineOrGeneratorElementType(enterType)) : enterType;
      }
      // Guess the return type of __enter__
      return PyUnionType.createWeakType(withType);
    }
    return PyAnyType.getUnknown();
  }

  public @Nullable PyType getTypeFromDocString() {
    String typeName = null;
    final String name = getName();
    final StructuredDocString targetDocString = getStructuredDocString();
    if (targetDocString != null) {
      typeName = targetDocString.getParamType(null);
      if (typeName == null) {
        typeName = targetDocString.getParamType(name);
      }
    }
    if (typeName == null && PyUtil.isAttribute(this)) {
      final PyClass cls = getContainingClass();
      if (cls != null) {
        final StructuredDocString classDocString = cls.getStructuredDocString();
        if (classDocString != null) {
          typeName = classDocString.getParamType(name);
        }
      }
    }
    if (typeName != null) {
      return PyLegacyDocstringTypeParser.getTypeByName(this, typeName);
    }
    return null;
  }

  public static @Nullable PyType getTypeFromComment(PyTargetExpressionImpl targetExpression) {
    String docComment = DocStringUtil.getAttributeDocComment(targetExpression);
    if (docComment != null) {
      StructuredDocString structuredDocString = DocStringUtil.parse(docComment, targetExpression);
      String typeName = structuredDocString.getParamType(null);
      if (typeName == null) {
        typeName = structuredDocString.getParamType(targetExpression.getName());
      }
      if (typeName != null) {
        return PyLegacyDocstringTypeParser.getTypeByName(targetExpression, typeName);
      }
    }
    return null;
  }

  private @Nullable PyType getTypeFromIteration(@NotNull TypeEvalContext context) {
    PyExpression target = null;
    PyExpression source = null;
    boolean isAsync = false;
    PyForStatement forStatement = PsiTreeUtil.getParentOfType(this, PyForStatement.class);
    if (forStatement != null) {
      final PyForPart forPart = forStatement.getForPart();
      final PyExpression expr = forPart.getTarget();
      if (PsiTreeUtil.isAncestor(expr, this, false)) {
        target = expr;
        source = forPart.getSource();
        isAsync = forStatement.isAsync();
      }
    }
    final PyComprehensionElement comprh = PsiTreeUtil.getParentOfType(this, PyComprehensionElement.class);
    if (comprh != null) {
      for (PyComprehensionForComponent c : comprh.getForComponents()) {
        final PyExpression expr = c.getIteratorVariable();
        if (PsiTreeUtil.isAncestor(expr, this, false)) {
          target = expr;
          source = c.getIteratedList();
          isAsync = c.isAsync();
        }
      }
    }
    if (source != null) {
      final PyType sourceType = context.getType(source);
      final PyType type = getIterationType(sourceType, this, isAsync, context);
      target = PyPsiUtils.flattenParens(target);
      if (type != null && (target instanceof PyTupleExpression || target instanceof PyListLiteralExpression)) {
        return getTargetTypeFromIterableUnpacking(this, (PySequenceExpression)target, null, type, context);
      }
      if (target == this && type != null) {
        return type;
      }
    }
    return null;
  }

  private static @Nullable PyType getIterationType(@Nullable PyType iterableType, @NotNull TypeEvalContext context) {
    if (iterableType instanceof PyTupleType tupleType) {
      return tupleType.getIteratedItemType();
    }
    if (iterableType instanceof PyClassType classType) {
      final PyType element = PyTypeChecker.getIteratedItemType(classType, context);
      if (element != null) {
        return element;
      }
    }
    return PyAnyType.getUnknown();
  }

  // TODO migrate this to matching against typing.Iterable protocol with PyTypeUtil.convertToType
  public static @Nullable PyType getIterationType(@Nullable PyType iterableType, @NotNull PsiElement anchor,
                                                  boolean isAsync, @NotNull TypeEvalContext context) {
    if (iterableType instanceof PyTupleType tupleType) {
      return tupleType.getIteratedItemType();
    }
    if (iterableType instanceof PyUnionType) {
      return ((PyUnionType)iterableType).map(member -> getIterationType(member, anchor, isAsync, context));
    }
    if (!isAsync) {
      if (!isUnknown(iterableType) && PyABCUtil.isSubtype(iterableType, PyNames.ITERABLE, context)) {
        final Ref<PyType> iterateCallType = PyCallExpressionHelper.getSpecialMethodCallType(iterableType, PyNames.ITER, List.of(), context);
        if (iterateCallType != null) {
          return getIteratedItemType(iterateCallType.get(), anchor, context, false);
        }
        final Ref<PyType> nextMethodCallType = getNextMethodCallType(iterableType, anchor, context, false);
        if (nextMethodCallType != null) {
          return nextMethodCallType.get();
        }
        final Ref<PyType> getItemCallType = PyCallExpressionHelper.getSpecialMethodCallType(iterableType, PyNames.GETITEM,
                                                                                            List.of(), context);
        if (getItemCallType != null) {
          return getItemCallType.get();
        }
      }
    }
    else {
      if (iterableType != null && PyABCUtil.isSubtype(iterableType, PyNames.ASYNC_ITERABLE, context)) {
        final Ref<PyType> iterateCallType = PyCallExpressionHelper.getSpecialMethodCallType(iterableType, PyNames.AITER,
                                                                                            List.of(), context);
        if (iterateCallType != null) {
          return getIteratedItemType(iterateCallType.get(), anchor, context, true);
        }
      }
    }
    return PyAnyType.getUnknown();
  }

  private static @Nullable PyType getIteratedItemType(@Nullable PyType type,
                                                      @NotNull PsiElement anchor,
                                                      @NotNull TypeEvalContext context,
                                                      boolean async) {
    final Ref<PyType> nextMethodCallType = getNextMethodCallType(type, anchor, context, async);
    if (nextMethodCallType != null && !isUnknown(nextMethodCallType.get())) {
      if (async) {
        return PyTypeUtil.derefOrUnknown(PyTypingTypeProvider.unwrapCoroutineReturnType(nextMethodCallType.get()));
      }
      return nextMethodCallType.get();
    }
    if (type instanceof PyClassType pyClassType && pyClassType.isParameterized()) {
      return pyClassType.getIteratedItemType();
    }
    return PyAnyType.getUnknown();
  }

  private static @Nullable Ref<PyType> getNextMethodCallType(@Nullable PyType type,
                                                             @NotNull PsiElement anchor,
                                                             @NotNull TypeEvalContext context,
                                                             boolean async) {
    final String nextMethodName = async
                                  ? PyNames.ANEXT
                                  : !LanguageLevel.forElement(anchor).isPython2()
                                    ? PyNames.DUNDER_NEXT
                                    : PyNames.NEXT;
    return PyCallExpressionHelper.getSpecialMethodCallType(type, nextMethodName, List.of(), context);
  }

  private @Nullable PyType getTypeFromExcept(@NotNull TypeEvalContext context) {
    PyExceptPart exceptPart = PsiTreeUtil.getParentOfType(this, PyExceptPart.class);
    if (exceptPart == null || exceptPart.getTarget() != this) {
      return PyAnyType.getUnknown();
    }
    final PyExpression exceptClass = PyPsiUtils.flattenParens(exceptPart.getExceptClass());
    if (exceptClass instanceof PyTupleExpression tuple) {
      List<PyType> members = ContainerUtil.map(tuple.getElements(), element -> getExceptionInstanceType(element, context));
      return PyUnionType.unionOrUnknown(members);
    }
    return getExceptionInstanceType(exceptClass, context);
  }

  private static @Nullable PyType getExceptionInstanceType(@Nullable PyExpression exceptClass, @NotNull TypeEvalContext context) {
    if (exceptClass == null) return PyAnyType.getUnknown();
    if (context.getType(exceptClass) instanceof PyClassType classType && classType.isDefinition()) {
      return classType.toInstance();
    }
    return PyAnyType.getUnknown();
  }

  @Override
  public @Nullable QualifiedName asQualifiedName() {
    if (myQualifiedName == null) {
      myQualifiedName = PyPsiUtils.asQualifiedName(this);
    }
    return myQualifiedName;
  }

  @Override
  public String toString() {
    return super.toString() + ": " + getName();
  }

  @Override
  public Icon getIcon(final int flags) {
    if (isQualified() || PsiTreeUtil.getStubOrPsiParentOfType(this, PyDocStringOwner.class) instanceof PyClass) {
      return IconManager.getInstance().getPlatformIcon(com.intellij.ui.PlatformIcons.Field);
    }
    return IconManager.getInstance().getPlatformIcon(com.intellij.ui.PlatformIcons.Variable);
  }

  @Override
  public boolean isQualified() {
    PyTargetExpressionStub stub = getStub();
    if (stub != null) {
      return stub.isQualified();
    }
    return getQualifier() != null;
  }

  @Override
  public @NotNull List<PsiElement> multiResolveAssignedValue(@NotNull PyResolveContext resolveContext) {
    final TypeEvalContext context = resolveContext.getTypeEvalContext();

    if (context.maySwitchToAST(this)) {
      final PyExpression value = findAssignedValue();
      return value != null
             ? ContainerUtil.filter(PyUtil.multiResolveTopPriority(value, resolveContext), Objects::nonNull)
             : Collections.emptyList();
    }
    else {
      final QualifiedName qName = getAssignedQName();

      if (qName != null && qName.getComponentCount() != 0) {
        final ScopeOwner owner = ScopeUtil.getScopeOwner(this);
        if (owner != null) {
          return PyResolveUtil.resolveQualifiedNameInScope(qName, owner, context);
        }
      }

      return Collections.emptyList();
    }
  }

  @Override
  public @Nullable QualifiedName getAssignedQName() {
    return Ref.deref(getAssignedReferenceQualifiedName(this));
  }

  @Override
  public QualifiedName getCalleeName() {
    return Ref.deref(getAssignedCallCalleeQualifiedName(this));
  }

  @Override
  public @NotNull PsiReference getReference() {
    return getReference(PyResolveContext.defaultContext(TypeEvalContext.codeInsightFallback(getProject())));
  }

  @Override
  public @NotNull PsiPolyVariantReference getReference(final @NotNull PyResolveContext resolveContext) {
    if (isQualified()) {
      return new PyQualifiedReference(this, resolveContext);
    }
    return new PyTargetReference(this, resolveContext);
  }

  @Override
  public @NotNull SearchScope getUseScope() {
    if (isQualified()) {
      return super.getUseScope();
    }
    final ScopeOwner owner = ScopeUtil.getScopeOwner(this);
    if (owner != null) {
      final Scope scope = ControlFlowCache.getScope(owner);
      if (scope.isGlobal(getName())) {
        return GlobalSearchScope.projectScope(getProject());
      }
      if (scope.isNonlocal(getName())) {
        return new LocalSearchScope(getContainingFile());
      }
    }

    // find highest level function containing our var
    PyElement container = this;
    while (true) {
      PyElement parentContainer = PsiTreeUtil.getParentOfType(container, PyFunction.class, PyClass.class);
      if (parentContainer instanceof PyClass) {
        if (isQualified()) {
          return super.getUseScope();
        }
        break;
      }
      if (parentContainer == null) {
        break;
      }
      container = parentContainer;
    }
    if (container instanceof PyFunction) {
      return new LocalSearchScope(container);
    }
    return super.getUseScope();
  }

  @Override
  public PyClass getContainingClass() {
    final PyTargetExpressionStub stub = getStub();
    if (stub != null) {
      final StubElement parentStub = stub.getParentStub();
      if (parentStub instanceof PyClassStub) {
        return ((PyClassStub)parentStub).getPsi();
      }
      if (parentStub instanceof PyFunctionStub) {
        final StubElement functionParent = parentStub.getParentStub();
        if (functionParent instanceof PyClassStub) {
          return ((PyClassStub)functionParent).getPsi();
        }
      }

      return null;
    }

    return PyTargetExpression.super.getContainingClass();
  }

  @Override
  public ItemPresentation getPresentation() {
    return new PyElementPresentation(this);
  }

  @Override
  public @Nullable String getDocStringValue() {
    final PyTargetExpressionStub stub = getStub();
    if (stub != null) {
      return stub.getDocString();
    }
    return PyTargetExpression.super.getDocStringValue();
  }

  @Override
  public @Nullable StructuredDocString getStructuredDocString() {
    return DocStringUtil.getStructuredDocString(this);
  }

  @Override
  public void subtreeChanged() {
    super.subtreeChanged();
    myQualifiedName = null;
  }

  @Override
  public @Nullable String getQualifiedName() {
    return QualifiedNameFinder.getQualifiedName(this);
  }

  @Override
  public @Nullable String getTypeCommentAnnotation() {
    return getTypeCommentAnnotationFromStubOrPsi(this);
  }

  @Override
  public boolean hasAssignedValue() {
    final PyTargetExpressionStub stub = getStub();
    if (stub != null) {
      return stub.hasAssignedValue();
    }
    return findAssignedValue() != null;
  }

  public static @Nullable Ref<QualifiedName> getAssignedReferenceQualifiedName(@NotNull PyTargetExpression psi) {
    final PyTargetExpressionStub stub = psi.getStub();
    if (stub != null) {
      if (stub.getInitializerType() == PyTargetExpressionStub.InitializerType.ReferenceExpression) {
        return Ref.create(stub.getInitializer());
      }
      return null;
    }
    final PyExpression value = psi.findAssignedValue();
    return value instanceof PyReferenceExpression ? Ref.create(((PyReferenceExpression)value).asQualifiedName()) : null;
  }

  public static @Nullable Ref<QualifiedName> getAssignedCallCalleeQualifiedName(@NotNull PyTargetExpression psi) {
    final PyTargetExpressionStub stub = psi.getStub();
    if (stub != null) {
      final PyTargetExpressionStub.InitializerType initializerType = stub.getInitializerType();
      if (initializerType == PyTargetExpressionStub.InitializerType.CallExpression) {
        return Ref.create(stub.getInitializer());
      }
      else if (initializerType == PyTargetExpressionStub.InitializerType.Custom) {
        final CustomTargetExpressionStub customStub = stub.getCustomStub(CustomTargetExpressionStub.class);
        if (customStub != null) {
          final QualifiedName calleeName = customStub.getCalleeName();
          return calleeName != null ? Ref.create(calleeName) : null;
        }
      }
      return null;
    }
    final PyExpression value = psi.findAssignedValue();
    return value instanceof PyCallExpression ? Ref.create(PyPsiUtils.asQualifiedName(((PyCallExpression)value).getCallee())) : null;
  }

  private static @Nullable PyLiteralKind getAssignedLiteralKind(@NotNull PyTargetExpression psi) {
    final PyTargetExpressionStub stub = psi.getStub();
    if (stub != null) {
      if (stub.getInitializerType() == PyTargetExpressionStub.InitializerType.Other) {
        return stub.getAssignedLiteralKind();
      }
      return null;
    }
    final PyExpression value = psi.findAssignedValue();
    return PyLiteralKind.fromExpression(value);
  }

  private static @Nullable String getAssignedLiteralValue(@NotNull PyTargetExpression psi) {
    final PyTargetExpressionStub stub = psi.getStub();
    if (stub != null) {
      if (stub.getInitializerType() == PyTargetExpressionStub.InitializerType.Other) {
        return stub.getAssignedLiteralValue();
      }
      return null;
    }
    return getAssignedLiteralValueText(psi.findAssignedValue());
  }

  /**
   * The textual value of a literal assignment used to rebuild a {@link PyLiteralType} without AST, paired with
   * {@link PyLiteralKind#fromExpression}. Returns {@code null} for kinds that don't carry a literal type
   * ({@code FLOAT}/{@code NONE}), for non-plain strings (bytes, f-strings, Python 2) and for a string that
   * {@link PyEvaluator#evaluateStringLiteral} does not fold, so the stub-based and AST-based type inference stay consistent.
   */
  @ApiStatus.Internal
  public static @Nullable String getAssignedLiteralValueText(@Nullable PyExpression value) {
    if (value instanceof PyNumericLiteralExpression numeric && numeric.isIntegerLiteral()) {
      final BigInteger bigInt = numeric.getBigIntegerValue();
      return bigInt.toString();
    }
    if (value instanceof PyBoolLiteralExpression bool) {
      return String.valueOf(bool.getValue());
    }
    if (value instanceof PyStringLiteralExpression string
        && !string.isInterpolated()
        && !LanguageLevel.forElement(string).isPython2()
        && !string.getStringElements().isEmpty()
        && ContainerUtil.and(string.getStringElements(), element -> element instanceof PyPlainStringElement && !element.isBytes())) {
      return PyEvaluator.evaluateStringLiteral(string);
    }
    return null;
  }
}
