// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl;

import com.intellij.codeInsight.controlflow.ControlFlowUtil;
import com.intellij.codeInsight.controlflow.Instruction;
import com.intellij.lang.ASTNode;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.UserDataHolderEx;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.stubs.IStubElementType;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.ui.IconManager;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.PlatformIcons;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyElementTypes;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters;
import com.jetbrains.python.codeInsight.controlflow.CallInstruction;
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache;
import com.jetbrains.python.codeInsight.controlflow.FlowContext;
import com.jetbrains.python.codeInsight.controlflow.PyDataFlow;
import com.jetbrains.python.codeInsight.controlflow.PyFinallyFailExitInstruction;
import com.jetbrains.python.codeInsight.controlflow.PyRaiseInstruction;
import com.jetbrains.python.codeInsight.controlflow.PyWithContextExitInstruction;
import com.jetbrains.python.codeInsight.controlflow.Reachability;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.documentation.docstrings.DocStringUtil;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.Property;
import com.jetbrains.python.psi.PsiQuery;
import com.jetbrains.python.psi.PyAnnotation;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyElementKnownDecorators;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyKnownDecorator;
import com.jetbrains.python.psi.PyKnownDecoratorUtil;
import com.jetbrains.python.psi.PyLambdaExpression;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyParameter;
import com.jetbrains.python.psi.PyParameterList;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyRecursiveElementVisitor;
import com.jetbrains.python.psi.PyReturnStatement;
import com.jetbrains.python.psi.PyStatement;
import com.jetbrains.python.psi.PyStatementList;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypeParameterList;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.PyWithStatement;
import com.jetbrains.python.psi.PyYieldExpression;
import com.jetbrains.python.psi.StructuredDocString;
import com.jetbrains.python.psi.icons.PythonPsiApiIcons;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.stubs.PyAnnotationOwnerStub;
import com.jetbrains.python.psi.stubs.PyClassStub;
import com.jetbrains.python.psi.stubs.PyFunctionStub;
import com.jetbrains.python.psi.stubs.PyTargetExpressionStub;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyCallableParameter;
import com.jetbrains.python.psi.types.PyCallableParameterImpl;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.PyFunctionTypeImpl;
import com.jetbrains.python.psi.types.PyNeverType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypedDictType;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.PyUnpackedTypedDictTypeImpl;
import com.jetbrains.python.psi.types.TaintTrackingCache;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.sdk.legacy.PythonSdkUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.intellij.openapi.util.text.StringUtil.notNullize;
import static com.intellij.util.containers.ContainerUtil.map;
import static com.jetbrains.python.ast.PyAstFunction.Modifier.CLASSMETHOD;
import static com.jetbrains.python.ast.PyAstFunction.Modifier.STATICMETHOD;
import static com.jetbrains.python.psi.impl.PyCallExpressionHelper.interpretAsModifierWrappingCall;
import static com.jetbrains.python.psi.impl.PyDeprecationUtilKt.extractDeprecationMessageFromDecorator;

public class PyFunctionImpl extends PyBaseElementImpl<PyFunctionStub> implements PyFunction {
  private static final TaintTrackingCache.CacheKey<PyType> RETURN_STATEMENT_TYPE_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("returnStatementType", TaintTrackingCache.ElementRetention.WEAK);
  private static final TaintTrackingCache.CacheKey<Map<PyFunction, Modifier>> WRAPPING_MODIFIERS_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("wrappingModifiersOfChildren", TaintTrackingCache.ElementRetention.WEAK);
  private static final TaintTrackingCache.CacheKey<List<PyAssignmentStatement>> ATTRIBUTES_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("functionAttributes", TaintTrackingCache.ElementRetention.WEAK);

  private static final Key<Map<PyFunctionStub, Modifier>>
    WRAPPING_MODIFIERS_OF_STUB_CHILDREN = Key.create("wrappingModifiersOfStubChildren");

  public PyFunctionImpl(ASTNode astNode) {
    super(astNode);
  }

  public PyFunctionImpl(final PyFunctionStub stub) {
    this(stub, PyElementTypes.FUNCTION_DECLARATION);
  }

  public PyFunctionImpl(PyFunctionStub stub, IElementType nodeType) {
    super(stub, nodeType);
  }

  /** @deprecated use {@link #PyFunctionImpl(PyFunctionStub, IElementType)}. */
  @Deprecated(forRemoval = true)
  public PyFunctionImpl(PyFunctionStub stub, IStubElementType<?, ?> nodeType) {
    this(stub, (IElementType)nodeType);
  }

  private class CachedStructuredDocStringProvider implements CachedValueProvider<StructuredDocString> {
    @Override
    public @Nullable Result<StructuredDocString> compute() {
      final PyFunctionImpl f = PyFunctionImpl.this;
      return Result.create(DocStringUtil.getStructuredDocString(f), f);
    }
  }

  private final @NotNull CachedStructuredDocStringProvider myCachedStructuredDocStringProvider = new CachedStructuredDocStringProvider();
  private volatile @Nullable Boolean myIsGenerator;

  @Override
  public @Nullable String getName() {
    final PyFunctionStub stub = getStub();
    if (stub != null) {
      return stub.getName();
    }

    return PyFunction.super.getName();
  }

  @Override
  public @NotNull PsiElement setName(@NotNull String name) throws IncorrectOperationException {
    final ASTNode nameElement = PyUtil.createNewName(this, name);
    final ASTNode nameNode = getNameNode();
    if (nameNode != null) {
      getNode().replaceChild(nameNode, nameElement);
    }
    return this;
  }

  @Override
  public Icon getIcon(int flags) {
    PyPsiUtils.assertValid(this);
    final Property property = getProperty();
    if (property != null) {
      if (property.getGetter().valueOrNull() == this) {
        return PythonPsiApiIcons.PropertyGetter;
      }
      if (property.getSetter().valueOrNull() == this) {
        return PythonPsiApiIcons.PropertySetter;
      }
      if (property.getDeleter().valueOrNull() == this) {
        return PythonPsiApiIcons.PropertyDeleter;
      }
      return PlatformIcons.PROPERTY_ICON;
    }
    IconManager iconManager = IconManager.getInstance();
    if (getContainingClass() != null) {
      return iconManager.getPlatformIcon(com.intellij.ui.PlatformIcons.Method);
    }
    return iconManager.getPlatformIcon(com.intellij.ui.PlatformIcons.Function);
  }

  @Override
  public @NotNull List<PyCallableParameter> getParameters(@NotNull TypeEvalContext context) {
    return Optional
      .ofNullable(context.getType(this))
      .filter(PyCallableType.class::isInstance)
      .map(PyCallableType.class::cast)
      .map(callableType -> callableType.getParameters(context))
      .orElseGet(() -> map(getParameterList().getParameters(), PyCallableParameterImpl::psi));
  }

  @Override
  public @Nullable PyClass getContainingClass() {
    final PyFunctionStub stub = getStub();
    if (stub != null) {
      final StubElement<?> parentStub = stub.getParentStub();
      if (parentStub instanceof PyClassStub) {
        return ((PyClassStub)parentStub).getPsi();
      }

      return null;
    }

    return PyFunction.super.getContainingClass();
  }

  @Override
  public @Nullable PyType getReturnType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    for (PyTypeProvider typeProvider : PyTypeProvider.EP_NAME.getExtensionList()) {
      final Ref<PyType> returnTypeRef = typeProvider.getReturnType(this, context);
      if (returnTypeRef != null) {
        return PyTypingTypeProvider.removeNarrowedTypeIfNeeded(derefType(returnTypeRef, typeProvider));
      }
    }

    return getInferredReturnType(context);
  }

  @Override
  public @Nullable PyType getInferredReturnType(@NotNull TypeEvalContext context) {
    PyType inferredType = PyAnyType.getUnknown();
    if (context.allowReturnTypes(this)) {
      final PyType returnType = getReturnStatementType(context);
      final Pair<PyType, PyType> yieldSendTypePair = getYieldExpressionType(context);
      if (yieldSendTypePair != null) {
        inferredType = PyTypingTypeProvider.wrapInGeneratorType(yieldSendTypePair.first, yieldSendTypePair.second, returnType, this);
      }
      else {
        inferredType = returnType;
      }
    }
    inferredType = PyNeverType.toNoReturnIfNeeded(inferredType);
    return PyTypingTypeProvider.removeNarrowedTypeIfNeeded(PyTypingTypeProvider.toAsyncIfNeeded(this, inferredType));
  }

  private static @Nullable PyType derefType(@NotNull Ref<PyType> typeRef, @NotNull PyTypeProvider typeProvider) {
    final PyType type = typeRef.get();
    if (type != null) {
      type.assertValid(typeProvider.toString());
    }
    return type;
  }

  @Override
  public ItemPresentation getPresentation() {
    return new PyElementPresentation(this) {
      @Override
      public @NotNull String getPresentableText() {
        return notNullize(getName(), PyNames.UNNAMED_ELEMENT) + getParameterList().getPresentableText(true);
      }
    };
  }

  public static class YieldCollector extends PyRecursiveElementVisitor {
    public List<PyYieldExpression> getYieldExpressions() {
      return myYieldExpressions;
    }

    private final List<PyYieldExpression> myYieldExpressions = new ArrayList<>();

    @Override
    public void visitPyYieldExpression(@NotNull PyYieldExpression node) {
      myYieldExpressions.add(node);
    }

    @Override
    public void visitPyFunction(@NotNull PyFunction node) {
      // Ignore nested functions
    }

    @Override
    public void visitPyLambdaExpression(@NotNull PyLambdaExpression node) {
      // Ignore nested lambdas
    }

    @Override
    public void visitPyClass(@NotNull PyClass node) {
      // Ignore nested classes
    }
  }

  /**
   * @return pair of YieldType and SendType. Null when there are no yields
   */
  private @Nullable Pair<PyType, PyType> getYieldExpressionType(final @NotNull TypeEvalContext context) {
    final PyStatementList statements = getStatementList();
    final YieldCollector visitor = new YieldCollector();
    statements.accept(visitor);
    final List<PyType> yieldTypes = map(visitor.getYieldExpressions(), it -> it.getYieldType(context));
    final List<PyType> sendTypes = map(visitor.getYieldExpressions(), it -> it.getSendType(context));
    if (!yieldTypes.isEmpty()) {
      return Pair.create(PyUnionType.unionOrUnknown(yieldTypes), PyUnionType.unionOrUnknown(sendTypes));
    }
    return null;
  }

  @Override
  public @Nullable PyType getReturnStatementType(@NotNull TypeEvalContext context) {
    return context.cacheReturn(RETURN_STATEMENT_TYPE_CACHE_KEY, this, null,
                               () -> getReturnStatementTypeNoCache(context));
  }

  private @Nullable PyType getReturnStatementTypeNoCache(@NotNull TypeEvalContext context) {
    final List<PyStatement> returnPoints = getReturnPoints(context);
    final List<PyType> types = new ArrayList<>();
    boolean hasReturn = false;

    for (var point : returnPoints) {
      if (point instanceof PyReturnStatement returnStatement) {
        hasReturn = true;
        final PyExpression expr = returnStatement.getExpression();
        types.add(expr != null ? context.getType(expr) : PyBuiltinCache.getInstance(this).getNoneTypeOrUnknown());
      }
      else {
        types.add(PyBuiltinCache.getInstance(this).getNoneTypeOrUnknown());
      }
    }

    if ((isGeneratedStub() || PyKnownDecoratorUtil.hasAbstractDecorator(this, context)) && !hasReturn) {
      if (PyUtil.isInitMethod(this)) {
        return PyBuiltinCache.getInstance(this).getNoneTypeOrUnknown();
      }
      return PyAnyType.getUnknown();
    }
    return PyUnionType.unionOrNever(types);
  }

  @Override
  public @NotNull List<PyStatement> getReturnPoints(@NotNull TypeEvalContext context) {
    return collectReturnPoints(this, context, true);
  }

  /**
   * Implements {@link PyFunction#getReturnPoints(TypeEvalContext)}.
   *
   * @param inspectCalleeBodies if false, a call stops the flow only when its callee has an annotated {@code NoReturn} return type.
   *                            Use false to analyze the body of a callee, so that the analysis does not go into the callees of the callee.
   * @see CallInstruction#isNoReturnCall(TypeEvalContext, boolean)
   */
  @ApiStatus.Internal
  public static @NotNull List<PyStatement> collectReturnPoints(@NotNull PyFunction function,
                                                               @NotNull TypeEvalContext context,
                                                               boolean inspectCalleeBodies) {
    final PyDataFlow dataFlow = ControlFlowCache.getDataFlow(function, new FlowContext(context, false));
    final Instruction[] flow = dataFlow.getInstructions();

    class ReturnPointCollector {
      final List<PyStatement> returnPoints = new ArrayList<>();
      boolean collectImplicitReturn = true;

      ControlFlowUtil.Operation checkInstruction(@NotNull Instruction instruction) {
        if (dataFlow.getReachability(instruction) != Reachability.REACHABLE) {
          return ControlFlowUtil.Operation.CONTINUE;
        }
        if (instruction instanceof PyFinallyFailExitInstruction exitInstruction) {
          // Most nodes in try-part are connected to finally-fail-part,
          // but we will only be interested in explicit return statements.
          boolean oldCollectImplicitReturn = collectImplicitReturn;
          collectImplicitReturn = false;
          walkCFG(exitInstruction.getBegin().num());
          collectImplicitReturn = oldCollectImplicitReturn;
          return ControlFlowUtil.Operation.CONTINUE;
        }
        if (instruction instanceof CallInstruction ci && ci.isNoReturnCall(context, inspectCalleeBodies)) {
          return ControlFlowUtil.Operation.CONTINUE;
        }
        if (instruction instanceof PyRaiseInstruction) {
          return ControlFlowUtil.Operation.CONTINUE;
        }
        if (instruction instanceof PyWithContextExitInstruction withExit) {
          if (collectImplicitReturn && withExit.isSuppressingExceptions(context)) {
            returnPoints.add(PsiTreeUtil.getParentOfType(withExit.getElement(), PyWithStatement.class));
          }
          return ControlFlowUtil.Operation.CONTINUE;
        }
        final PsiElement element = instruction.getElement();
        if (!(element instanceof PyStatement statement)) {
          return ControlFlowUtil.Operation.NEXT;
        }
        if (collectImplicitReturn || statement instanceof PyReturnStatement) {
          returnPoints.add(statement);
        }
        return ControlFlowUtil.Operation.CONTINUE;
      }

      void walkCFG(int startInstruction) {
        ControlFlowUtil.iteratePrev(startInstruction, flow, this::checkInstruction);
      }
    }

    ReturnPointCollector collector = new ReturnPointCollector();
    collector.walkCFG(flow.length - 1);
    return collector.returnPoints;
  }

  @Override
  public @Nullable String getDeprecationMessage() {
    PyFunctionStub stub = getStub();
    if (stub != null) {
      return stub.getDeprecationMessage();
    }
    return extractDeprecationMessage();
  }

  public @Nullable String extractDeprecationMessage() {
    String deprecationMessageFromDecorator = extractDeprecationMessageFromDecorator(this);
    if (deprecationMessageFromDecorator != null) {
      return deprecationMessageFromDecorator;
    }
    PyStatementList statementList = getStatementList();
    return PyFunction.extractDeprecationMessage(Arrays.asList(statementList.getStatements()));
  }

  @Override
  public PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    for (PyTypeProvider provider : PyTypeProvider.EP_NAME.getExtensionList()) {
      final PyType type = provider.getCallableType(this, context);
      if (type != null) {
        return type;
      }
    }
    List<PyCallableParameter> parameters = new ArrayList<>();
    for (PyParameter parameter : getParameterList().getParameters()) {
      if (parameter instanceof PyNamedParameter namedParameter &&
          namedParameter.isKeywordContainer() &&
          context.getType(namedParameter) instanceof PyTypedDictType typedDictType) {
        PyUnpackedTypedDictTypeImpl keywordContainerType = new PyUnpackedTypedDictTypeImpl(typedDictType);
        parameters.add(PyCallableParameterImpl.keywordContainerNonPsi(parameter.getName(), keywordContainerType));
      }
      else {
        parameters.add(PyCallableParameterImpl.psi(parameter));
      }
    }
    return new PyFunctionTypeImpl(this, parameters);
  }

  @Override
  public String getDocStringValue() {
    final PyFunctionStub stub = getStub();
    if (stub != null) {
      return stub.getDocString();
    }
    return PyFunction.super.getDocStringValue();
  }

  @Override
  public @Nullable StructuredDocString getStructuredDocString() {
    return CachedValuesManager.getCachedValue(this, myCachedStructuredDocStringProvider);
  }

  private boolean isGeneratedStub() {
    VirtualFile vFile = getContainingFile().getVirtualFile();
    if (vFile != null) {
      vFile = vFile.getParent();
      if (vFile != null) {
        vFile = vFile.getParent();
        if (vFile != null && vFile.getName().equals(PythonSdkUtil.SKELETON_DIR_NAME)) {
          return true;
        }
      }
    }
    return false;
  }

  @Override
  protected void acceptPyVisitor(PyElementVisitor pyVisitor) {
    pyVisitor.visitPyFunction(this);
  }

  @Override
  public int getTextOffset() {
    return PyFunction.super.getTextOffset();
  }

  @Override
  public String toString() {
    return super.toString() + "('" + getName() + "')";
  }

  @Override
  public void subtreeChanged() {
    super.subtreeChanged();
    ControlFlowCache.clear(this);
    myIsGenerator = null;
  }

  @Override
  public @Nullable Property getProperty() {
    final PyClass containingClass = getContainingClass();
    if (containingClass != null) {
      return containingClass.findPropertyByCallable(this);
    }
    return null;
  }

  @Override
  public @Nullable String getAnnotationValue() {
    final PyAnnotationOwnerStub stub = getStub();
    if (stub != null) {
      return stub.getAnnotation();
    }
    return PyFunction.super.getAnnotationValue();
  }

  @Override
  public @Nullable String getTypeCommentAnnotation() {
    return getTypeCommentAnnotationFromStubOrPsi(this);
  }

  @Override
  public @NotNull SearchScope getUseScope() {
    final ScopeOwner scopeOwner = ScopeUtil.getScopeOwner(this);
    if (scopeOwner instanceof PyFunction) {
      return new LocalSearchScope(scopeOwner);
    }
    return super.getUseScope();
  }

  /**
   * Looks for two standard decorators to a function, or a wrapping assignment that closely follows it.
   *
   * @return a flag describing what was detected.
   */
  @Override
  public @Nullable Modifier getModifier() {
    final PyKnownDecorator decorator = getClassOrStaticMethodDecorator();
    if (decorator != null) {
      if (decorator.isClassMethod()) {
        return CLASSMETHOD;
      }
      else if (decorator.isStaticMethod()) {
        return STATICMETHOD;
      }
    }

    final String funcName = getName();

    final PyClass cls = getContainingClass();
    if (cls != null) {
      // implicit staticmethod __new__
      if (PyNames.NEW.equals(funcName) && cls.isNewStyleClass(null)) {
        return STATICMETHOD;
      }

      final LanguageLevel level = LanguageLevel.forElement(this);

      // implicit classmethod __init_subclass__
      if (PyNames.INIT_SUBCLASS.equals(funcName) && level.isAtLeast(LanguageLevel.PYTHON36)) {
        return CLASSMETHOD;
      }

      // implicit classmethod __class_getitem__
      if (PyNames.CLASS_GETITEM.equals(funcName) && level.isAtLeast(LanguageLevel.PYTHON37)) {
        return CLASSMETHOD;
      }
    }

    final PyFunctionStub stub = getStub();
    if (stub != null) {
      return getWrappingModifiersOfStubChildren(stub.getParentStub()).get(stub);
    }

    PsiElement parent = getParent();
    return parent != null ? getWrappingModifiersOfChildren(parent).get(this) : null;
  }

  /** The modifiers from wrapping assignments such as {@code f = staticmethod(f)}. A file change gives a new stub. */
  private static @NotNull Map<PyFunctionStub, Modifier> getWrappingModifiersOfStubChildren(@NotNull StubElement<?> parent) {
    if (!(parent instanceof UserDataHolderEx holder)) return findWrappingModifiersOfStubChildren(parent);
    Map<PyFunctionStub, Modifier> cached = holder.getUserData(WRAPPING_MODIFIERS_OF_STUB_CHILDREN);
    return cached != null
           ? cached
           : holder.putUserDataIfAbsent(WRAPPING_MODIFIERS_OF_STUB_CHILDREN, findWrappingModifiersOfStubChildren(parent));
  }

  private static @NotNull Map<PyFunctionStub, Modifier> findWrappingModifiersOfStubChildren(@NotNull StubElement<?> parent) {
    List<StubElement<?>> children = parent.getChildrenStubs();
    PyCodeInsightCounters.add(PyCodeInsightCounters.Counter.FUNCTION_MODIFIER_SIBLING_VISITS, children.size());
    Map<String, Modifier> laterWrappers = new HashMap<>();
    Map<PyFunctionStub, Modifier> result = new HashMap<>();
    // Backwards, so that a function gets the nearest wrapping assignment after it
    for (StubElement<?> child : ContainerUtil.iterateBackward(children)) {
      if (child instanceof PyTargetExpressionStub target) {
        Modifier modifier = getWrappingModifier(target);
        if (modifier != null) laterWrappers.put(target.getName(), modifier);
      }
      else if (child instanceof PyFunctionStub function) {
        Modifier modifier = laterWrappers.get(function.getName());
        if (modifier != null) result.put(function, modifier);
      }
    }
    return result.isEmpty() ? Collections.emptyMap() : result;
  }

  private static @Nullable Modifier getWrappingModifier(@NotNull PyTargetExpressionStub target) {
    if (target.getInitializerType() != PyTargetExpressionStub.InitializerType.CallExpression) return null;
    QualifiedName initializer = target.getInitializer();
    if (initializer == null) return null;
    if (initializer.matches(PyNames.CLASSMETHOD)) return CLASSMETHOD;
    if (initializer.matches(PyNames.STATICMETHOD)) return STATICMETHOD;
    return null;
  }

  /** The AST variant. It resolves the wrapper, so any PSI change drops the answer. */
  private static @NotNull Map<PyFunction, Modifier> getWrappingModifiersOfChildren(@NotNull PsiElement parent) {
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(parent.getProject(), parent.getContainingFile());
    return context.cacheReturn(WRAPPING_MODIFIERS_CACHE_KEY, parent, Collections.emptyMap(),
                               () -> findWrappingModifiersOfChildren(parent));
  }

  private static @NotNull Map<PyFunction, Modifier> findWrappingModifiersOfChildren(@NotNull PsiElement parent) {
    Set<PyFunction> earlierFunctions = new HashSet<>();
    Set<String> earlierNames = new HashSet<>();
    Map<PyFunction, Modifier> result = new HashMap<>();
    long visited = 0;
    for (PsiElement child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
      visited++;
      if (child instanceof PyFunction function) {
        earlierFunctions.add(function);
        ContainerUtil.addIfNotNull(earlierNames, function.getName());
      }
      else if (child instanceof PyAssignmentStatement assignment && assignsAnyName(assignment, earlierNames)) {
        for (Pair<PyExpression, PyExpression> targetToValue : assignment.getTargetsToValuesMapping()) {
          Pair<PyFunction, Modifier> wrapped = getWrappedEarlierFunction(targetToValue, earlierNames, earlierFunctions);
          if (wrapped != null) result.putIfAbsent(wrapped.getFirst(), wrapped.getSecond());
        }
      }
    }
    PyCodeInsightCounters.add(PyCodeInsightCounters.Counter.FUNCTION_MODIFIER_SIBLING_VISITS, visited);
    return result.isEmpty() ? Collections.emptyMap() : result;
  }

  /** The earlier function that a target and its value such as {@code f = staticmethod(f)} wrap, with its modifier. */
  private static @Nullable Pair<PyFunction, Modifier> getWrappedEarlierFunction(@NotNull Pair<PyExpression, PyExpression> targetToValue,
                                                                                @NotNull Set<String> earlierNames,
                                                                                @NotNull Set<PyFunction> earlierFunctions) {
    if (!(targetToValue.getFirst() instanceof PyTargetExpression target)) return null;
    if (!(targetToValue.getSecond() instanceof PyCallExpression call)) return null;
    String name = target.getName();
    // The name first: the interpretation resolves the argument of the call
    if (name == null || !earlierNames.contains(name)) return null;
    Pair<String, PyFunction> wrapperToFunction = interpretAsModifierWrappingCall(call);
    if (wrapperToFunction == null) return null;
    PyFunction function = wrapperToFunction.getSecond();
    if (!name.equals(function.getName()) || !earlierFunctions.contains(function)) return null;
    return Pair.create(function, PyNames.CLASSMETHOD.equals(wrapperToFunction.getFirst()) ? CLASSMETHOD : STATICMETHOD);
  }

  // A cheap check before getTargetsToValuesMapping, which walks the statement
  private static boolean assignsAnyName(@NotNull PyAssignmentStatement assignment, @NotNull Set<String> names) {
    for (PyExpression target : assignment.getTargets()) {
      if (target instanceof PyTargetExpression targetExpression && names.contains(targetExpression.getName())) {
        return true;
      }
    }
    return false;
  }

  @Override
  public boolean isGenerator() {
    final PyFunctionStub stub = getStub();
    if (stub != null) {
      return stub.isGenerator();
    }

    Boolean result = myIsGenerator;
    if (result == null) {
      Ref<Boolean> containsYield = Ref.create(false);
      getStatementList().accept(new PyRecursiveElementVisitor() {
        @Override
        public void visitPyYieldExpression(@NotNull PyYieldExpression node) {
          containsYield.set(true);
        }

        @Override
        public void visitPyFunction(@NotNull PyFunction node) {
          // Ignore nested functions
        }

        @Override
        public void visitPyLambdaExpression(@NotNull PyLambdaExpression node) {
          // Ignore lambdas
        }

        @Override
        public void visitPyClass(@NotNull PyClass node) {
          // Ignore nested classes
        }

        @Override
        public void visitElement(@NotNull PsiElement element) {
          if (!containsYield.get()) {
            super.visitElement(element);
          }
        }
      });
      myIsGenerator = result = containsYield.get();
    }
    return result;
  }

  @Override
  public boolean isAsync() {
    final PyFunctionStub stub = getStub();
    if (stub != null) {
      return stub.isAsync();
    }
    return PyFunction.super.isAsync();
  }

  @Override
  public boolean onlyRaisesNotImplementedError() {
    final PyFunctionStub stub = getStub();
    if (stub != null) {
      return stub.onlyRaisesNotImplementedError();
    }

    return PyFunction.super.onlyRaisesNotImplementedError();
  }

  /**
   * When a function is decorated many decorators, finds the deepest builtin decorator:
   * <pre>
   * &#x40;foo
   * &#x40;classmethod <b># &lt;-- that's it</b>
   * &#x40;bar
   * def moo(cls):
   * &nbsp;&nbsp;pass
   * </pre>
   *
   * @return name of the built-in decorator, or null (even if there are non-built-in decorators).
   */
  private @Nullable PyKnownDecorator getClassOrStaticMethodDecorator() {
    TypeEvalContext context = TypeEvalContext.codeInsightFallback(getProject());
    PyElementKnownDecorators knownDecorators = PyKnownDecoratorUtil.knownDecoratorsOf(this, context);
    return knownDecorators.findLastWithTrait(decorator -> decorator.isClassMethod() || decorator.isStaticMethod());
  }

  @Override
  public @Nullable String getQualifiedName() {
    return QualifiedNameFinder.getQualifiedName(this);
  }

  @Override
  public @NotNull List<PyAssignmentStatement> findAttributes() {
    /*
     * TODO: This method if insanely heavy since it unstubs foreign files.
     * Need to save stubs and use them somehow.
     *
     */
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(getProject(), getContainingFile());
    return context.cacheReturn(ATTRIBUTES_CACHE_KEY, this, Collections.emptyList(), () -> findAttributesStatic(this));
  }

  @Override
  public @NotNull PyParameterList getParameterList() {
    return getRequiredStubOrPsiChild(PyElementTypes.PARAMETER_LIST, PyParameterList.class);
  }

  @Override
  public @Nullable PyTypeParameterList getTypeParameterList() {
    return getStubOrPsiChild(PyElementTypes.TYPE_PARAMETER_LIST, PyTypeParameterList.class);
  }

  @Override
  public @Nullable PyDecoratorList getDecoratorList() {
    return getStubOrPsiChild(PyElementTypes.DECORATOR_LIST, PyDecoratorList.class);
  }

  @Override
  public @Nullable PyAnnotation getAnnotation() {
    return getStubOrPsiChild(PyElementTypes.ANNOTATION, PyAnnotation.class);
  }

  /**
   * @param self should be this
   */
  private static @NotNull List<PyAssignmentStatement> findAttributesStatic(final @NotNull PsiElement self) {
    final List<PyAssignmentStatement> result = new ArrayList<>();
    for (final PyAssignmentStatement statement : new PsiQuery<>(self).siblings(PyAssignmentStatement.class)
      .getElements()) {
      for (final PyQualifiedExpression targetExpression : new PsiQuery<PsiElement>(statement.getTargets())
        .filter(new PsiQuery.PsiFilter<>(PyQualifiedExpression.class))
        .getElements()) {
        final PyExpression qualifier = targetExpression.getQualifier();
        if (qualifier == null) {
          continue;
        }
        final PsiReference qualifierReference = qualifier.getReference();
        if (qualifierReference == null) {
          continue;
        }
        if (qualifierReference.isReferenceTo(self)) {
          result.add(statement);
        }
      }
    }
    return result;
  }
}
