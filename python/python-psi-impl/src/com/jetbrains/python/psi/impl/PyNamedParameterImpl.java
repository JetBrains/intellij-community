// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl;

import com.intellij.lang.ASTNode;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.ContributedReferenceHost;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceService;
import com.intellij.psi.impl.source.resolve.reference.ReferenceProvidersRegistry;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.stubs.IStubElementType;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.ui.IconManager;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyElementTypes;
import com.jetbrains.python.ast.PyAstFunction;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.psi.PyAnnotation;
import com.jetbrains.python.psi.PyArgumentList;
import com.jetbrains.python.psi.PyBinaryExpression;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyCallable;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyConditionalExpression;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyForStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyIfPart;
import com.jetbrains.python.psi.PyIfStatement;
import com.jetbrains.python.psi.PyLambdaExpression;
import com.jetbrains.python.psi.PyMatchStatement;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyParameterList;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyRecursiveElementVisitor;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.stubs.PyAnnotationOwnerStub;
import com.jetbrains.python.psi.stubs.PyNamedParameterStub;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyCallableParameter;
import com.jetbrains.python.psi.types.PyCallableParameterImpl;
import com.jetbrains.python.psi.types.PyClassTypeImpl;
import com.jetbrains.python.psi.types.PyFunctionType;
import com.jetbrains.python.psi.types.PySelfType;
import com.jetbrains.python.psi.types.PyStructuralType;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.jetbrains.python.psi.types.PyNoneTypeKt.isNoneType;
import static com.jetbrains.python.psi.types.PyTypeUtilKt.isUnknown;


public class PyNamedParameterImpl extends PyBaseElementImpl<PyNamedParameterStub> implements PyNamedParameter, ContributedReferenceHost {
  public PyNamedParameterImpl(ASTNode astNode) {
    super(astNode);
  }

  public PyNamedParameterImpl(final PyNamedParameterStub stub) {
    this(stub, PyElementTypes.NAMED_PARAMETER);
  }

  public PyNamedParameterImpl(final PyNamedParameterStub stub, IElementType nodeType) {
    super(stub, nodeType);
  }

  /** @deprecated use {@link #PyNamedParameterImpl(PyNamedParameterStub, IElementType)}. */
  @Deprecated(forRemoval = true)
  public PyNamedParameterImpl(final PyNamedParameterStub stub, IStubElementType<?, ?> nodeType) {
    this(stub, (IElementType)nodeType);
  }

  @Override
  public final PsiReference @NotNull [] getReferences() {
    return ReferenceProvidersRegistry.getReferencesFromProviders(this, PsiReferenceService.Hints.NO_HINTS);
  }

  @Override
  public @Nullable String getName() {
    final PyNamedParameterStub stub = getStub();
    if (stub != null) {
      return stub.getName();
    }
    else {
      return PyNamedParameter.super.getName();
    }
  }

  @Override
  public int getTextOffset() {
    return PyNamedParameter.super.getTextOffset();
  }

  @Override
  public @NotNull PsiElement setName(@NotNull String name) throws IncorrectOperationException {
    final ASTNode oldNameIdentifier = getNameIdentifierNode();
    if (oldNameIdentifier != null) {
      final ASTNode nameElement = PyUtil.createNewName(this, name);
      getNode().replaceChild(oldNameIdentifier, nameElement);
    }
    return this;
  }

  @Override
  protected void acceptPyVisitor(PyElementVisitor pyVisitor) {
    pyVisitor.visitPyNamedParameter(this);
  }

  @Override
  public boolean isPositionalContainer() {
    final PyNamedParameterStub stub = getStub();
    if (stub != null) {
      return stub.isPositionalContainer();
    }
    else {
      return PyNamedParameter.super.isPositionalContainer();
    }
  }

  @Override
  public boolean isKeywordContainer() {
    final PyNamedParameterStub stub = getStub();
    if (stub != null) {
      return stub.isKeywordContainer();
    }
    else {
      return PyNamedParameter.super.isKeywordContainer();
    }
  }

  @Override
  public @Nullable PyExpression getDefaultValue() {
    final PyNamedParameterStub stub = getStub();
    if (stub != null && stub.getDefaultValueText() == null) {
      return null;
    }
    return PyNamedParameter.super.getDefaultValue();
  }

  @Override
  public boolean hasDefaultValue() {
    final PyNamedParameterStub stub = getStub();
    if (stub != null) {
      return stub.getDefaultValueText() != null;
    }
    return PyNamedParameter.super.hasDefaultValue();
  }

  @Override
  public @Nullable String getDefaultValueText() {
    final PyNamedParameterStub stub = getStub();
    if (stub != null) {
      return stub.getDefaultValueText();
    }
    return PyNamedParameter.super.getDefaultValueText();
  }

  @Override
  public @Nullable PyType getArgumentType(@NotNull TypeEvalContext context) {
    return PyCallableParameterImpl.psi(this).getArgumentType(context);
  }

  @Override
  public @Nullable PyAnnotation getAnnotation() {
    return getStubOrPsiChild(PyElementTypes.ANNOTATION, PyAnnotation.class);
  }

  @Override
  public @Nullable String getAnnotationValue() {
    final PyAnnotationOwnerStub stub = getStub();
    if (stub != null) {
      return stub.getAnnotation();
    }
    return PyNamedParameter.super.getAnnotationValue();
  }

  @Override
  public @NotNull Icon getIcon(final int flags) {
    return IconManager.getInstance().getPlatformIcon(com.intellij.ui.PlatformIcons.Parameter);
  }

  protected @Nullable PyCallable getContainingCallable(@NotNull PyParameterList parameterList) {
    return parameterList.getContainingCallable();
  }

  @Override
  public @Nullable PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    final PsiElement parent = getParentByStub();
    if (parent instanceof PyParameterList) {
      var callable = getContainingCallable((PyParameterList)parent);
      if (callable != null) {
        if (callable instanceof PyFunction func) {
          final Ref<PyType> resultRef = getTypeFromProviders(this, func, context);
          if (resultRef != null) {
            return resultRef.get();
          }
          if (isSelf()) {
            // must be 'self' or 'cls'
            final PyType implicitType = getImplicitSelfType(func);
            if (implicitType != null) {
              return implicitType;
            }
          }
        }
        if (callable instanceof PyLambdaExpression lambda) {
          var lambdaType = context.getType(lambda);
          var parameters = lambdaType instanceof PyFunctionType funcType ? funcType.getParameters(context) : null;
          if (parameters != null) {
            var parameter = ContainerUtil.find(parameters, param -> Objects.equals(param.getName(), getName()));
            if (parameter != null) {
              var result = parameter.getType(context);
              if (result != null) {
                return result;
              }
            }
          }
        }
        if (isKeywordContainer()) {
          final PyType keywordContainerType = PyTypeUtil.toKeywordContainerType(this, PyAnyType.getUnknown());
          return keywordContainerType != null ? keywordContainerType : PyAnyType.getUnknown();
        }
        if (isPositionalContainer()) {
          final PyType positionalContainerType = PyTypeUtil.toPositionalContainerType(this, PyAnyType.getUnknown());
          return positionalContainerType != null ? positionalContainerType : PyAnyType.getUnknown();
        }
        if (context.maySwitchToAST(this)) {
          final PyExpression defaultValue = getDefaultValue();
          if (defaultValue != null) {
            final PyType type = PyTypeUtil.widenLiteralAndNumeric(context.getType(defaultValue));
            if (type != null && !isNoneType(type)) {
              if (type instanceof PyTupleType) {
                return PyUnionType.createWeakType(type);
              }
              return type;
            }
          }
        }
        // Guess the type from file-local calls under an assumed type to prevent recursion.
        if (context.allowCallContext(this)) {
          final PyType assumedResult = context.assumeType(this, PyAnyType.getUnknown(), ctx -> {
            final List<PyType> types = new ArrayList<>();
            final PyResolveContext resolveContext = PyResolveContext.defaultContext(ctx);
            final PyCallableParameter parameter = PyCallableParameterImpl.psi(this);

            processLocalCalls(
              callable, call -> {
                StreamEx
                  .of(call.multiMapArguments(resolveContext))
                  .flatCollection(mapping -> mapping.getMappedParameters().entrySet())
                  .filter(entry -> parameter.equals(entry.getValue()))
                  .map(Map.Entry::getKey)
                  .nonNull()
                  .map(ctx::getType)
                  .filter(it -> !isUnknown(it))
                  .forEach(types::add);
                return true;
              }
            );

            return types.isEmpty() ? null : PyUnionType.createWeakType(PyUnionType.unionOrUnknown(types));
          });
          if (assumedResult != null) {
            return assumedResult;
          }
        }
        final PyType typeFromUsages = getTypeFromUsages(context, new HashSet<>());
        if (typeFromUsages != null) {
          return typeFromUsages;
        }
      }
    }
    return PyAnyType.getUnknown();
  }

  /**
   * Returns the type of the unannotated {@code self} or {@code cls} parameter of {@code function}, or {@code null} for a function
   * outside a class.
   */
  @ApiStatus.Internal
  public static @Nullable PyType getImplicitSelfType(@NotNull PyFunction function) {
    final PyClass containingClass = function.getContainingClass();
    if (containingClass == null) return null;
    final boolean isDefinition = PyUtil.isNewMethod(function) || function.getModifier() == PyAstFunction.Modifier.CLASSMETHOD;
    return new PySelfType(new PyClassTypeImpl(containingClass, isDefinition));
  }

  private static boolean isGuessedParameter(@NotNull PyNamedParameter parameter) {
    return parameter.getAnnotationValue() == null &&
           parameter.getTypeCommentAnnotation() == null &&
           !parameter.hasDefaultValue() &&
           !parameter.isSelf() &&
           !parameter.isPositionalContainer() &&
           !parameter.isKeywordContainer();
  }

  private static @Nullable Ref<PyType> getTypeFromProviders(@NotNull PyNamedParameter parameter,
                                                            @NotNull PyFunction function,
                                                            @NotNull TypeEvalContext context) {
    for (PyTypeProvider provider : PyTypeProvider.EP_NAME.getExtensionList()) {
      final Ref<PyType> resultRef = provider.getParameterType(parameter, function, context);
      if (resultRef != null) return resultRef;
    }
    return null;
  }

  @Override
  public ItemPresentation getPresentation() {
    return new PyElementPresentation(this);
  }

  private static @Nullable PyType getForwardedParameterType(@NotNull PyCallableParameter callableParameter,
                                                            @NotNull TypeEvalContext context,
                                                            @NotNull Set<PyNamedParameter> visited) {
    if (!(callableParameter.getParameter() instanceof PyNamedParameterImpl parameter) || !isGuessedParameter(parameter)) {
      return callableParameter.getType(context);
    }

    final PsiElement parent = parameter.getParentByStub();
    if (parent instanceof PyParameterList parameterList && parameterList.getContainingCallable() instanceof PyFunction function) {
      final Ref<PyType> resultRef = getTypeFromProviders(parameter, function, context);
      if (resultRef != null) return resultRef.get();
    }
    return parameter.getTypeFromUsages(context, visited);
  }

  private @Nullable PyType getTypeFromUsages(@NotNull TypeEvalContext context, @NotNull Set<PyNamedParameter> visited) {
    if (!context.maySwitchToAST(this) || !visited.add(this)) return null;

    final Set<String> usedAttributes = new LinkedHashSet<>();
    final ScopeOwner owner = ScopeUtil.getScopeOwner(this);
    final String name = getName();

    final Ref<Boolean> noneComparison = Ref.create(false);
    final PyResolveContext resolveContext = PyResolveContext.defaultContext(context);

    if (owner != null && name != null) {
      // TODO revise this whole approach to constructing structural types.
      //  Instead of selectively skipping conditional branches in a visitor, use CFG and consider
      //  all attribute access reachable on the original untyped parameter, not intercepted by
      //  reassignments or type narrowing.
      owner.accept(new PyRecursiveElementVisitor() {
        @Override
        public void visitPyElement(@NotNull PyElement node) {
          if (node instanceof ScopeOwner && node != owner) {
            return;
          }
          if (node instanceof PyQualifiedExpression expr) {
            final PyExpression qualifier = expr.getQualifier();
            if (qualifier != null) {
              final String attributeName = expr.getReferencedName();
              final PyExpression referencedExpr = node instanceof PyBinaryExpression && PyNames.isRightOperatorName(attributeName) ?
                                                  ((PyBinaryExpression)node).getRightExpression() : qualifier;
              if (attributeName != null && isReferenceToParameter(referencedExpr)) {
                usedAttributes.add(attributeName);
              }
            }
            else if (isReferenceToParameter(expr)) {
              StreamEx.of(getParametersByCallArgument(expr, context))
                .nonNull()
                .map(parameter -> getForwardedParameterType(parameter, context, visited))
                .select(PyStructuralType.class)
                .forEach(type -> usedAttributes.addAll(type.getAttributeNames()));
            }
          }
          super.visitPyElement(node);
        }

        @Override
        public void visitPyIfStatement(@NotNull PyIfStatement node) {
          final PyExpression ifCondition = node.getIfPart().getCondition();
          if (ifCondition != null) {
            ifCondition.accept(this);
          }
          for (PyIfPart part : node.getElifParts()) {
            final PyExpression elseIfCondition = part.getCondition();
            if (elseIfCondition != null) {
              elseIfCondition.accept(this);
            }
          }
        }

        @Override
        public void visitPyCallExpression(@NotNull PyCallExpression node) {
          Optional
            .ofNullable(node.getCallee())
            .filter(callee -> "len".equals(callee.getName()) && isReferenceToParameter(node.getArgument(0, PyReferenceExpression.class)))
            .map(PyExpression::getReference)
            .map(PsiReference::resolve)
            .filter(element -> PyBuiltinCache.getInstance(element).isBuiltin(element))
            .ifPresent(callable -> usedAttributes.add(PyNames.LEN));

          super.visitPyCallExpression(node);
        }

        @Override
        public void visitPyForStatement(@NotNull PyForStatement node) {
          if (isReferenceToParameter(node.getForPart().getSource())) {
            usedAttributes.add(node.isAsync() ? PyNames.AITER : PyNames.ITER);
          }

          super.visitPyForStatement(node);
        }

        @Override
        public void visitPyMatchStatement(@NotNull PyMatchStatement node) {
          PyExpression subject = node.getSubject();
          if (subject != null) {
            subject.accept(this);
          }
        }

        @Override
        public void visitPyConditionalExpression(@NotNull PyConditionalExpression node) {
          PyExpression condition = node.getCondition();
          if (condition != null) {
            condition.accept(this);
          }
        }

        @Override
        public void visitPyBinaryExpression(@NotNull PyBinaryExpression node) {
          super.visitPyBinaryExpression(node);

          if (noneComparison.get() || !node.isOperator(PyNames.IS) && !node.isOperator("isnot")) return;

          final PyExpression lhs = node.getLeftExpression();
          final PyExpression rhs = node.getRightExpression();

          boolean lhsIsParam = isReferenceToParameter(lhs);
          boolean rhsIsParam = isReferenceToParameter(rhs);
          if (lhsIsParam ^ rhsIsParam) {
            final PyExpression other = lhsIsParam ? rhs : lhs;
            if (other != null && isNoneType(context.getType(other))) {
              noneComparison.set(true);
            }
          }
        }

        @Contract("null -> false")
        private boolean isReferenceToParameter(@Nullable PsiElement element) {
          if (element == null) return false;
          if (!(element instanceof PyReferenceExpression || element instanceof PyTargetExpression)) return false;
          if (((PyQualifiedExpression)element).isQualified()) return false;
          List<@Nullable PsiElement> definitions = PyUtil.multiResolveTopPriority(element, resolveContext);
          // No definition reaches an unresolved name or a name in unreachable code, and such a name is no usage of the parameter.
          return !definitions.isEmpty() && ContainerUtil.all(definitions, e -> e == PyNamedParameterImpl.this);
        }
      });
    }

    if (!usedAttributes.isEmpty()) {
      final PyStructuralType structuralType = new PyStructuralType(usedAttributes, true);
      return noneComparison.get() ? PyUnionType.unionOrUnknown(structuralType, PyBuiltinCache.getInstance(this).getNoneTypeOrUnknown()) : structuralType;
    }

    return null;
  }

  private @NotNull List<PyCallableParameter> getParametersByCallArgument(@NotNull PsiElement element, @NotNull TypeEvalContext context) {
    final PyArgumentList argumentList = PsiTreeUtil.getParentOfType(element, PyArgumentList.class);
    if (argumentList != null) {
      boolean elementIsArgument = false;
      for (PyExpression argument : argumentList.getArgumentExpressions()) {
        if (PyPsiUtils.flattenParens(argument) == element) {
          elementIsArgument = true;
          break;
        }
      }
      final PyCallExpression callExpression = argumentList.getCallExpression();
      if (elementIsArgument && callExpression != null) {
        final PyExpression callee = callExpression.getCallee();
        if (callee instanceof PyReferenceExpression calleeReferenceExpr) {
          final PyExpression firstQualifier = PyPsiUtils.getFirstQualifier(calleeReferenceExpr);
          final PsiReference ref = firstQualifier.getReference();
          if (ref != null && ref.isReferenceTo(this)) {
            return Collections.emptyList();
          }
        }
        final PyResolveContext resolveContext = PyResolveContext.defaultContext(context);
        return callExpression.multiMapArguments(resolveContext)
          .stream()
          .flatMap(mapping -> mapping.getMappedParameters().entrySet().stream())
          .filter(entry -> entry.getKey() == element)
          .map(Map.Entry::getValue)
          .collect(Collectors.toList());
      }
    }
    return Collections.emptyList();
  }

  private static void processLocalCalls(@NotNull PyCallable function, @NotNull Processor<? super PyCallExpression> processor) {
    final PsiFile file = function.getContainingFile();
    final String name = function.getName();
    if (file != null && name != null) {
      // Text search is faster than ReferencesSearch in LocalSearchScope
      final String text = file.getText();
      for (int pos = text.indexOf(name); pos != -1; pos = text.indexOf(name, pos + 1)) {
        final PsiReference ref = file.findReferenceAt(pos);
        if (ref != null && ref.isReferenceTo(function)) {
          final PyCallExpression expr = PsiTreeUtil.getParentOfType(file.findElementAt(pos), PyCallExpression.class);
          if (expr != null && !processor.process(expr)) {
            return;
          }
        }
      }
    }
  }

  @Override
  public String toString() {
    return super.toString() + "('" + getName() + "')";
  }

  @Override
  public @NotNull SearchScope getUseScope() {
    final ScopeOwner owner = ScopeUtil.getScopeOwner(this);
    if (owner instanceof PyFunction) {
      return owner.getUseScope();
    }
    return new LocalSearchScope(getContainingFile());
  }

  @Override
  public @Nullable String getTypeCommentAnnotation() {
    return getTypeCommentAnnotationFromStubOrPsi(this);
  }
}
