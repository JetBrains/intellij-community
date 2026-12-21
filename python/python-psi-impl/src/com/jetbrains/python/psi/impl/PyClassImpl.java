// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl;

import com.intellij.codeInsight.completion.CompletionUtilCoreImpl;
import com.intellij.lang.ASTNode;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveState;
import com.intellij.psi.StubBasedPsiElement;
import com.intellij.psi.scope.PsiScopeProcessor;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.stubs.IStubElementType;
import com.intellij.psi.stubs.StubBuildCachedValuesManager;
import com.intellij.psi.stubs.StubBuildCachedValuesManager.StubBuildCachedValueProvider;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.TokenSet;
import com.intellij.psi.util.CachedValueProvider.Result;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.ui.IconManager;
import com.intellij.ui.PlatformIcons;
import com.intellij.util.ArrayFactory;
import com.intellij.util.ArrayUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.MultiMap;
import com.jetbrains.python.PyCustomType;
import com.jetbrains.python.PyElementTypes;
import com.jetbrains.python.PyLanguageFacadeKt;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PythonDialectsTokenSetProvider;
import com.jetbrains.python.ast.PyAstFunction.Modifier;
import com.jetbrains.python.ast.impl.PyUtilCore;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters;
import com.jetbrains.python.codeInsight.PyDataclassParameters;
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.documentation.docstrings.DocStringUtil;
import com.jetbrains.python.psi.AccessDirection;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.Property;
import com.jetbrains.python.psi.PyArgumentList;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyCallable;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyKeywordArgument;
import com.jetbrains.python.psi.PyKnownDecorator;
import com.jetbrains.python.psi.PyKnownDecoratorUtil;
import com.jetbrains.python.psi.PyKnownDecorators;
import com.jetbrains.python.psi.PyNoneLiteralExpression;
import com.jetbrains.python.psi.PyParameter;
import com.jetbrains.python.psi.PyPossibleClassMember;
import com.jetbrains.python.psi.PyPsiFacade;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import com.jetbrains.python.psi.PySubscriptionExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypeDeclarationStatement;
import com.jetbrains.python.psi.PyTypeParameterList;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.PyWithItem;
import com.jetbrains.python.psi.PyWithStatement;
import com.jetbrains.python.psi.StructuredDocString;
import com.jetbrains.python.psi.impl.stubs.PyClassElementType;
import com.jetbrains.python.psi.impl.stubs.PyVersionSpecificStubBaseKt;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.PyResolveProcessor;
import com.jetbrains.python.psi.resolve.PyResolveUtil;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.resolve.RatedResolveResult;
import com.jetbrains.python.psi.stubs.PropertyStubStorage;
import com.jetbrains.python.psi.stubs.PyClassStub;
import com.jetbrains.python.psi.stubs.PyFunctionStub;
import com.jetbrains.python.psi.stubs.PyTargetExpressionStub;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyClassTypeImpl;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.TaintTrackingCache;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiUtil;
import com.jetbrains.python.toolbox.Maybe;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.intellij.openapi.util.text.StringUtil.join;
import static com.intellij.openapi.util.text.StringUtil.notNullize;
import static com.jetbrains.python.codeInsight.PyDataclassesKt.getDataclassInitVars;
import static com.jetbrains.python.codeInsight.PyDataclassesKt.parseDataclassParameters;
import static com.jetbrains.python.psi.PyUtil.as;
import static com.jetbrains.python.psi.impl.PyDeprecationUtilKt.extractDeprecationMessageFromDecorator;
import static java.util.Collections.emptySet;


public class PyClassImpl extends PyBaseElementImpl<PyClassStub> implements PyClass {
  private static final TaintTrackingCache.CacheKey<Boolean> NEW_STYLE_CLASS_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("newStyleClass", TaintTrackingCache.ElementRetention.WEAK);
  private static final TaintTrackingCache.CacheKey<List<PyClassLikeType>> SUPER_CLASS_TYPES_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("superClassTypes", TaintTrackingCache.ElementRetention.WEAK);
  private static final TaintTrackingCache.CacheKey<List<PyClassLikeType>> ANCESTOR_TYPES_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("ancestorTypes", TaintTrackingCache.ElementRetention.WEAK);
  private static final TaintTrackingCache.CacheKey<PyClassLikeType> PROTOCOL_META_CLASS_TYPE_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("protocolMetaClassType", TaintTrackingCache.ElementRetention.WEAK);

  public static class MROException extends Exception {
    public MROException(String s) {
      super(s);
    }
  }

  public static final PyClass[] EMPTY_ARRAY = new PyClassImpl[0];

  private volatile @Nullable List<PyTargetExpression> myInstanceAttributes;
  private volatile @Nullable List<PyTargetExpression> myFallbackInstanceAttributes;
  // Class attributes initialized in @classmethod-decorated methods
  private volatile @Nullable List<PyTargetExpression> myClassAttributesFromClassMethods;

  private volatile Map<String, Property> myLocalPropertyCache;
  private volatile @Nullable MethodsAtLevel myMethods;

  /** The methods of this class for the language level that selected its version-specific children. */
  private record MethodsAtLevel(@NotNull LanguageLevel level, @NotNull List<PyFunction> methods) {}

  private volatile @Nullable OwnMemberNames myOwnMemberNames;

  private record OwnMemberNames(@NotNull LanguageLevel level, boolean fromStub, @NotNull Set<String> names) {}

  @Override
  public PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    if (PyTypingTypeProvider.ANY.equals(getQualifiedName())) {
      return PyAnyType.getAny();
    }
    return new PyClassTypeImpl(this, true);
  }

  public PyClassImpl(@NotNull ASTNode astNode) {
    super(astNode);
  }

  public PyClassImpl(final @NotNull PyClassStub stub) {
    this(stub, PyElementTypes.CLASS_DECLARATION);
  }

  public PyClassImpl(final @NotNull PyClassStub stub, @NotNull IElementType nodeType) {
    super(stub, nodeType);
  }

  /** @deprecated use {@link #PyClassImpl(PyClassStub, IElementType)}. */
  @Deprecated(forRemoval = true)
  public PyClassImpl(final @NotNull PyClassStub stub, @NotNull IStubElementType<?, ?> nodeType) {
    this(stub, (IElementType)nodeType);
  }

  @Override
  public PsiElement setName(@NotNull String name) throws IncorrectOperationException {
    final ASTNode nameElement = PyUtil.createNewName(this, name);
    final ASTNode node = getNameNode();
    if (node != null) {
      getNode().replaceChild(node, nameElement);
    }
    return this;
  }

  @Override
  public @Nullable String getName() {
    final PyClassStub stub = getStub();
    if (stub != null) {
      return stub.getName();
    }
    else {
      return PyClass.super.getName();
    }
  }

  @Override
  public Icon getIcon(int flags) {
    return IconManager.getInstance().getPlatformIcon(PlatformIcons.Class);
  }

  @Override
  protected void acceptPyVisitor(PyElementVisitor pyVisitor) {
    pyVisitor.visitPyClass(this);
  }

  @Override
  public PyExpression @NotNull [] getSuperClassExpressions() {
    final PyArgumentList argList = getSuperClassExpressionList();
    if (argList != null) {
      return argList.getArguments();
    }
    return PyExpression.EMPTY_ARRAY;
  }

  public static @NotNull List<PyExpression> getUnfoldedSuperClassExpressions(@NotNull PyClass pyClass) {
    return StreamEx
      .of(pyClass.getSuperClassExpressions())
      .filter(expression -> !(expression instanceof PyKeywordArgument))
      .flatCollection(PyClassImpl::unfoldSuperClassExpression)
      .toList();
  }

  private static @NotNull List<PyExpression> unfoldSuperClassExpression(@NotNull PyExpression expression) {
    if (isSixWithMetaclassCall(expression)) {
      final PyExpression[] arguments = ((PyCallExpression)expression).getArguments();
      if (arguments.length > 1) {
        return ContainerUtil.subArrayAsList(arguments, 1, arguments.length);
      }
      else {
        return Collections.emptyList();
      }
    }
    // Heuristic: unfold Foo[Bar] to Foo for subscription expressions for superclasses
    else if (expression instanceof PySubscriptionExpression subscriptionExpr) {
      return Collections.singletonList(subscriptionExpr.getOperand());
    }

    return Collections.singletonList(expression);
  }

  public static boolean isSixWithMetaclassCall(@NotNull PyExpression expression) {
    if (expression instanceof PyCallExpression callExpression) {
      final PyExpression callee = callExpression.getCallee();

      if (callee instanceof PyReferenceExpression referenceExpression) {
        final QualifiedName sixWithMetaclass = QualifiedName.fromComponents("six", "with_metaclass");

        return PyResolveUtil.resolveImportedElementQNameLocally(referenceExpression).contains(sixWithMetaclass);
      }
    }

    return false;
  }

  @Override
  public final @NotNull List<PyClass> getAncestorClasses(final @Nullable TypeEvalContext context) {
    final List<PyClass> results = new ArrayList<>();
    for (final PyClassLikeType type : getAncestorTypes(notNullizeContext(context))) {
      if (type instanceof PyClassType classType) {
        results.add(classType.getPyClass());
      }
    }
    return results;
  }

  @Override
  public boolean isSubclass(PyClass parent, @Nullable TypeEvalContext context) {
    if (this == parent) {
      return true;
    }
    for (PyClass superclass : getAncestorClasses(context)) {
      if (parent == superclass) return true;
    }
    return false;
  }

  @Override
  public boolean isSubclass(@NotNull String superClassQName, @Nullable TypeEvalContext context) {
    if (superClassQName.equals(getQualifiedName())) {
      return true;
    }
    for (PyClassLikeType type : getAncestorTypes(notNullizeContext(context))) {
      if (type != null && superClassQName.equals(type.getClassQName())) {
        return true;
      }
    }
    return false;
  }

  @Override
  public @Nullable String getQualifiedName() {
    return QualifiedNameFinder.getQualifiedName(this);
  }

  @Override
  public @Nullable List<String> getSlots(@Nullable TypeEvalContext context) {
    final Set<String> result = new LinkedHashSet<>();

    final PyClassType currentType = new PyClassTypeImpl(this, true);
    final TypeEvalContext contextToUse = notNullizeContext(context);

    List<PyClassLikeType> meAndAncestors = ContainerUtil.concat(Collections.singletonList(currentType), getAncestorTypes(contextToUse));
    for (PyClassLikeType type : ContainerUtil.reverse(meAndAncestors)) {
      if (!(type instanceof PyClassType classType)) return null;

      final PyClass cls = classType.getPyClass();
      if (PyUtil.isObjectClass(cls)) {
        continue;
      }

      if (!cls.isNewStyleClass(contextToUse)) return null;

      result.removeAll(getNamesOfOwnAttributesThatHaveAssignedValues()); // remove slots that are shadowed by class attributes

      List<String> ownSlots = cls.getOwnSlots();
      if (ownSlots != null && ownSlots.contains(PyNames.DUNDER_DICT)) {
        return null; // not "viably slotted" due to __dict__ in __slots__
      }
      if (ownSlots == null) {
        // check @dataclass(slots=True)
        ownSlots = getOwnSlotsSynthesized(cls, contextToUse);
      }
      if (ownSlots == null) {
        return null; // not "viably slotted"
      }

      result.addAll(ownSlots);
    }

    return new ArrayList<>(result);
  }

  @Override
  public @Nullable List<String> getOwnSlots() {
    final PyClassStub stub = getStub();
    if (stub != null) {
      return stub.getSlots();
    }

    final PyTargetExpression slotsTargetExpr = ContainerUtil.find(getClassAttributes(), target -> PyNames.SLOTS.equals(target.getName()));
    if (slotsTargetExpr != null) {
      final PyExpression slotsValue = slotsTargetExpr.findAssignedValue();
      final LinkedHashSet<String> slots = new LinkedHashSet<>();
      if (slotsValue instanceof PyStringLiteralExpression stringLiteralExpression) {
        slots.add(stringLiteralExpression.getStringValue());
      }
      else {
        List<@NotNull String> slotsValues = PyUtilCore.strListValue(slotsValue);
        if (slotsValues != null) {
          slots.addAll(slotsValues);
        }
      }

      slots.removeAll(getNamesOfOwnAttributesThatHaveAssignedValues()); // remove slots that are shadowed by class attributes

      return new ArrayList<>(slots);
    }

    return null;
  }

  private Set<String> getNamesOfOwnAttributesThatHaveAssignedValues() {
    return getClassAttributes().stream()
      .filter(target -> target.hasAssignedValue() && target.getName() != null)
      .map(PyTargetExpression::getName).collect(Collectors.toSet());
  }


  /**
   * Returns null if this class is not made "viably slotted" via <code>@dataclass(slots=True)</code>.
   * Returns a list of all valid slotted attribute names otherwise.
   */
  @ApiStatus.Internal
  public static @Nullable List<@NotNull String> getOwnSlotsSynthesized(@NotNull PyClass cls, @NotNull TypeEvalContext context) {
    PyDataclassParameters dcParams = parseDataclassParameters(cls, context);
    if (dcParams != null && dcParams.getSlots()) {
      List<String> result = new ArrayList<>();
      var initVars = getDataclassInitVars(cls, dcParams, context);
      var initVarTargets = initVars == null ? emptySet() : ContainerUtil.map2Set(initVars, iv -> iv.getTargetExpression());
      var attributes = cls.getClassAttributes();

      for (PyTargetExpression target : attributes) {
        final String name = target.getName();
        if (name == null) continue;

        // Include only dataclass instance fields:
        // - must be an annotated field (PEP 526), not an unannotated class attribute
        // - must not be typing.ClassVar
        // - must not be dataclasses.InitVar
        final boolean isAnnotatedField = target.getAnnotation() != null || target.getParent() instanceof PyTypeDeclarationStatement;
        if (!isAnnotatedField) continue;
        if (PyTypingTypeProvider.isClassVar(target, context)) continue;
        if (initVarTargets.contains(target)) continue;

        result.add(name);
      }
      return result;
    }
    return null;
  }

  @Override
  public @Nullable List<@NotNull String> getOwnMatchArgs() {
    final PyClassStub stub = getStub();
    if (stub != null) {
      return stub.getMatchArgs();
    }

    final PyTargetExpression matchArgs = ContainerUtil.find(getClassAttributes(), target -> PyNames.MATCH_ARGS.equals(target.getName()));
    if (matchArgs != null) {
      final PyExpression value = matchArgs.findAssignedValue();
      return PyUtilCore.strListValue(value);
    }

    return null;
  }

  @Override
  public PyClass @NotNull [] getSuperClasses(@Nullable TypeEvalContext context) {
    final List<PyClassLikeType> superTypes = getSuperClassTypes(notNullizeContext(context));
    if (superTypes.isEmpty()) {
      return EMPTY_ARRAY;
    }
    final List<PyClass> result = new ArrayList<>();
    for (PyClassLikeType type : superTypes) {
      if (type instanceof PyClassType classType) {
        result.add(classType.getPyClass());
      }
    }
    return result.toArray(PyClass.EMPTY_ARRAY);
  }

  @Override
  public ItemPresentation getPresentation() {
    return new PyElementPresentation(this) {
      @Override
      public @NotNull String getPresentableText() {
        PyPsiUtils.assertValid(PyClassImpl.this);
        final StringBuilder result = new StringBuilder(notNullize(getName(), PyNames.UNNAMED_ELEMENT));
        final List<String> superClassesText = getSuperClassesText();
        if (!superClassesText.isEmpty()) {
          result.append("(");
          result.append(join(superClassesText, expr -> notNullize(expr, PyNames.UNNAMED_ELEMENT), ", "));
          result.append(")");
        }
        return result.toString();
      }
    };
  }

  private List<String> getSuperClassesText() {
    PyClassStub stub = getGreenStub();
    if (stub == null) {
      return ContainerUtil.map(getSuperClassExpressions(), PsiElement::getText);
    }
    else {
      return stub.getSuperClassesText();
    }
  }

  private static @NotNull List<PyClassLikeType> mroMerge(@NotNull List<List<PyClassLikeType>> sequences) throws MROException {
    List<PyClassLikeType> result = new LinkedList<>(); // need to insert to 0th position on linearize
    while (true) {
      ProgressManager.checkCanceled();
      // filter blank sequences
      final List<List<PyClassLikeType>> nonBlankSequences = new ArrayList<>(sequences.size());
      for (List<PyClassLikeType> item : sequences) {
        if (!item.isEmpty()) nonBlankSequences.add(item);
      }
      if (nonBlankSequences.isEmpty()) return result;
      // find a clean head
      boolean found = false;
      PyClassLikeType head = null; // to keep compiler happy; really head is assigned in the loop at least once.
      for (List<PyClassLikeType> seq : nonBlankSequences) {
        head = seq.getFirst();
        if (head == null) {
          seq.removeFirst();
          found = true;
          break;
        }
        boolean headInTails = false;
        for (List<PyClassLikeType> tailSeq : nonBlankSequences) {
          if (tailSeq.indexOf(head) > 0) { // -1 is not found, 0 is head, >0 is tail.
            headInTails = true;
            break;
          }
        }
        if (!headInTails) {
          found = true;
          break;
        }
        else {
          head = null; // as a signal
        }
      }
      if (!found) {
        // Inconsistent hierarchy results in TypeError
        throw new MROException("Inconsistent class hierarchy");
      }
      // our head is clean;
      result.add(head);
      // remove it from heads of other sequences
      if (head != null) {
        for (List<PyClassLikeType> seq : nonBlankSequences) {
          if (Comparing.equal(seq.getFirst(), head)) {
            seq.removeFirst();
          }
        }
      }
    } // we either return inside the loop or die by assertion
  }


  private static @NotNull List<PyClassLikeType> mroLinearize(@NotNull PyClassLikeType type,
                                                             boolean addThisType,
                                                             @NotNull TypeEvalContext context,
                                                             @NotNull Map<PyClassLikeType, Ref<List<PyClassLikeType>>> cache)
    throws MROException {
    final Ref<List<PyClassLikeType>> computed = cache.get(type);
    if (computed != null) {
      if (computed.isNull()) {
        throw new MROException("Circular class inheritance");
      }
      return computed.get();
    }
    cache.put(type, Ref.create());
    List<PyClassLikeType> result = null;
    try {
      final List<PyClassLikeType> bases = removeNotNullDuplicates(type.getSuperClassTypes(context));
      final List<List<PyClassLikeType>> baseClassMROs = new ArrayList<>(bases.size());
      for (PyClassLikeType base : bases) {
        if (base == null) {
          baseClassMROs.add(Collections.emptyList());
        }
        else if (base.isDefinition()) {
          baseClassMROs.add(mroLinearize(base, true, context, cache));
        }
        else {
          // Don't include ancestors of a metaclass instance
          List<PyClassLikeType> metaclassInstanceMro = new ArrayList<>();
          metaclassInstanceMro.add(base);
          if (base instanceof PyClassType classType) {
            final PyClassImpl pyClass = as(classType.getPyClass(), PyClassImpl.class);
            if (pyClass != null) {
              ContainerUtil.addIfNotNull(metaclassInstanceMro, pyClass.getImplicitSuper());
            }
          }
          baseClassMROs.add(metaclassInstanceMro);
        }
      }
      final int skippedGenericPos = findTypingGenericSkippedInMRO(bases, baseClassMROs);
      if (skippedGenericPos >= 0) {
        bases.remove(skippedGenericPos);
        baseClassMROs.remove(skippedGenericPos);
      }
      final List<List<PyClassLikeType>> lines = new ArrayList<>();
      for (List<PyClassLikeType> baseClassMRO : baseClassMROs) {
        if (!baseClassMRO.isEmpty()) {
          // mroMerge() updates passed MRO lists internally
          lines.add(new LinkedList<>(baseClassMRO));
        }
      }
      if (!bases.isEmpty()) {
        lines.add(bases);
      }
      result = mroMerge(lines);
      if (addThisType) {
        result.addFirst(type);
      }
      result = Collections.unmodifiableList(result);
    }
    finally {
      cache.put(type, Ref.create(result));
    }
    return result;
  }

  /**
   * Returns the position of {@code typing.Generic} in {@code bases} when the MRO of a later base also contains it, or -1.
   * At runtime, {@code __mro_entries__} of {@code typing.Generic[...]} removes this entry
   * when a later base is a parameterized generic class.
   * Otherwise, {@code typing.Generic} keeps its position.
   */
  private static int findTypingGenericSkippedInMRO(@NotNull List<PyClassLikeType> bases,
                                                   @NotNull List<List<PyClassLikeType>> baseClassMROs) {
    int genericPos = ContainerUtil.indexOf(bases, PyClassImpl::isTypingGeneric);
    if (genericPos < 0) return -1;
    for (int i = genericPos + 1; i < bases.size(); i++) {
      if (ContainerUtil.exists(baseClassMROs.get(i), PyClassImpl::isTypingGeneric)) {
        return genericPos;
      }
    }
    return -1;
  }

  private static boolean isTypingGeneric(@Nullable PyClassLikeType type) {
    return type instanceof PyCustomType customType && PyTypingTypeProvider.GENERIC.equals(customType.getClassQName());
  }

  private static @NotNull <T> List<T> removeNotNullDuplicates(@NotNull List<T> list) {
    final Set<T> distinct = new HashSet<>();
    final List<T> result = new ArrayList<>();
    for (T elem : list) {
      if (elem != null) {
        final boolean isUnique = distinct.add(elem);
        if (!isUnique) {
          continue;
        }
      }
      result.add(elem);
    }
    return result;
  }

  @Override
  public PyFunction @NotNull [] getMethodsInherited(@Nullable TypeEvalContext context) {
    List<PyFunction> collectedMethods = new ArrayList<>(Arrays.asList(getMethods()));

    for (PyClass superClass : getAncestorClasses(context)) {
      collectedMethods.addAll(Arrays.asList(superClass.getMethods()));
    }
    return collectedMethods.toArray(PyFunction.EMPTY_ARRAY);
  }

  @Override
  public PyFunction @NotNull [] getMethods() {
    // Do not cache the array: callers can change it, so each call gets a new one
    // subtreeChanged drops the methods, but a level can change without a PSI change
    final LanguageLevel level = getEffectiveLanguageLevelOfFile();
    MethodsAtLevel methods = myMethods;
    if (methods == null || methods.level() != level) {
      final TokenSet functionDeclarationTokens = PythonDialectsTokenSetProvider.getInstance().getFunctionDeclarationTokens();
      methods = new MethodsAtLevel(level, getClassChildrenList(functionDeclarationTokens, PyFunction.class));
      myMethods = methods;
    }
    return ContainerUtil.toArray(methods.methods(), PyFunction.ARRAY_FACTORY);
  }

  @Override
  public @NotNull Map<String, Property> getPropertiesInherited(@Nullable TypeEvalContext context) {
    initLocalProperties();
    Map<String, Property> propertiesHashMap = new HashMap<>(myLocalPropertyCache);

    for (PyClass superClass : getAncestorClasses(context)) {
      Map<String, Property> superClassProperties = superClass.getPropertiesInherited(context);
      for (Map.Entry<String, Property> entry : superClassProperties.entrySet()) {
        // Do not replace existing property in case superclass have it, keep only subclass properties
        propertiesHashMap.putIfAbsent(entry.getKey(), entry.getValue());
      }
    }
    return propertiesHashMap;
  }

  @Override
  public @NotNull Map<String, Property> getProperties() {
    initLocalProperties();
    return new HashMap<>(myLocalPropertyCache);
  }

  @Override
  public PyClass[] getNestedClasses() {
    return getClassChildren(TokenSet.create(PyElementTypes.CLASS_DECLARATION), PyClass.class, PyClass.ARRAY_FACTORY);
  }

  private <T extends StubBasedPsiElement<? extends StubElement<T>>> T @NotNull [] getClassChildren(@NotNull TokenSet elementTypes,
                                                                                                   @NotNull Class<T> childrenClass,
                                                                                                   @NotNull ArrayFactory<? extends T> factory) {
    return ContainerUtil.toArray(getClassChildrenList(elementTypes, childrenClass), factory);
  }

  private <T extends StubBasedPsiElement<? extends StubElement<T>>> @NotNull List<T> getClassChildrenList(@NotNull TokenSet elementTypes,
                                                                                                          @NotNull Class<T> childrenClass) {
    final List<T> result = new ArrayList<>();
    processClassLevelDeclarations(new PsiScopeProcessor() {
      @Override
      public boolean execute(@NotNull PsiElement element, @NotNull ResolveState state) {
        if (childrenClass.isInstance(element) && elementTypes.contains(((StubBasedPsiElement<?>)element).getIElementType())) {
          result.add(childrenClass.cast(element));
        }
        return true;
      }
    });
    return result;
  }

  @ApiStatus.Internal
  public static class NameFinder<T extends PyElement> implements Processor<T> {
    private final @NotNull TypeEvalContext myContext;
    private T myResult;
    private final String[] myNames;
    private int myLastResultIndex = -1;
    private PyClass myLastVisitedClass = null;

    public NameFinder(@NotNull TypeEvalContext context, String... names) {
      myContext = context;
      myNames = names;
      myResult = null;
    }

    public T getResult() {
      return myResult;
    }

    protected @Nullable PyClass getContainingClass(@NotNull T element) {
      return null;
    }

    @Override
    public boolean process(T target) {
      final PyClass currentClass = getContainingClass(target);
      // Stop when the current class changes and there was a result
      if (myLastVisitedClass != null && myLastVisitedClass != currentClass && myResult != null) {
        return false;
      }

      myLastVisitedClass = currentClass;

      final int index = ArrayUtil.indexOf(myNames, target.getName());
      // Do not depend on the order in which elements appear, always try to find the first one
      if (index >= 0) {
        if (myLastResultIndex == -1 ||
            index < myLastResultIndex ||
            index == myLastResultIndex && PyiUtil.isOverload(myResult, myContext) && !PyiUtil.isOverload(target, myContext)) {
          myLastResultIndex = index;
          myResult = target;

          if (index == 0 && !PyiUtil.isOverload(myResult, myContext)) {
            return false;
          }
        }
      }
      return true;
    }
  }

  private static class MultiNameFinder<T extends PyElement> implements Processor<T> {

    private final @NotNull List<T> myResult;

    private final String @NotNull [] myNames;

    private @Nullable PyClass myLastVisitedClass;

    MultiNameFinder(String @NotNull ... names) {
      myResult = new ArrayList<>();
      myNames = names;
      myLastVisitedClass = null;
    }

    @Override
    public boolean process(T t) {
      final PyClass currentClass = t instanceof PyPossibleClassMember classMember
                                   ? classMember.getContainingClass()
                                   : null;
      // Stop when the current class changes and there was a result
      if (myLastVisitedClass != null && currentClass != myLastVisitedClass && !myResult.isEmpty()) {
        return false;
      }

      myLastVisitedClass = currentClass;

      if (ArrayUtil.contains(t.getName(), myNames)) {
        myResult.add(t);
      }

      return true;
    }
  }

  @Override
  public PyFunction findMethodByName(final @Nullable String name, boolean inherited, @Nullable TypeEvalContext context) {
    if (name == null) return null;
    NameFinder<PyFunction> proc = new NameFinder<>(notNullizeContext(context), name);
    visitMethods(proc, inherited, context);
    return proc.getResult();
  }

  @ApiStatus.Internal
  @Override
  public PyFunction findMethodInImplementations(final String name, @Nullable TypeEvalContext context) {
    var proc = new NameFinder<PyFunction>(notNullizeContext(context), name);
    visitImplementationMethods(this, proc, context);
    return proc.getResult();
  }

  @Override
  public @NotNull List<PyFunction> multiFindMethodByName(@NotNull String name, boolean inherited, @Nullable TypeEvalContext context) {
    final MultiNameFinder<PyFunction> processor = new MultiNameFinder<>(name);
    visitMethods(processor, inherited, context);
    return processor.myResult;
  }

  @Override
  public @Nullable PyClass findNestedClass(String name, boolean inherited) {
    if (name == null) return null;
    NameFinder<PyClass> proc = new NameFinder<>(TypeEvalContext.codeInsightFallback(getProject()), name);
    visitNestedClasses(proc, inherited);
    return proc.getResult();
  }

  @Override
  public @Nullable PyFunction findInitOrNew(boolean inherited, final @Nullable TypeEvalContext context) {
    NameFinder<PyFunction> proc;
    if (isNewStyleClass(context)) {
      proc = new NameFinder<>(notNullizeContext(context), PyNames.INIT, PyNames.NEW) {
        @Override
        protected @Nullable PyClass getContainingClass(@NotNull PyFunction element) {
          return element.getContainingClass();
        }
      };
    }
    else {
      proc = new NameFinder<>(notNullizeContext(context), PyNames.INIT);
    }
    visitMethods(proc, inherited, context);
    return proc.getResult();
  }

  @Override
  public @NotNull List<PyFunction> multiFindInitOrNew(boolean inherited, @Nullable TypeEvalContext context) {
    final MultiNameFinder<PyFunction> processor = isNewStyleClass(context)
                                                  ? new MultiNameFinder<>(PyNames.INIT, PyNames.NEW)
                                                  : new MultiNameFinder<>(PyNames.INIT);

    visitMethods(processor, inherited, context);
    return processor.myResult;
  }

  private static final Maybe<PyCallable> UNKNOWN_CALL = new Maybe<>(); // denotes _not_ a PyFunction, actually
  private static final Maybe<PyCallable> NONE = new Maybe<>(null); // denotes an explicit None

  /**
   * @param filter returns true if the property is acceptable
   * @return the first property that filter accepted.
   */
  private @Nullable Property processPropertiesInClass(@Nullable Processor<? super Property> filter) {
    final Property decoratedProperty = processDecoratedProperties(filter);
    if (decoratedProperty != null) return decoratedProperty;

    if (getStub() != null) {
      return processStubProperties(filter);
    }
    else {
      // name = property(...) assignments from PSI
      for (PyTargetExpression target : getClassAttributes()) {
        final Property property = PropertyImpl.fromTarget(target);
        if (property != null && (filter == null || filter.process(property))) {
          return property;
        }
      }
    }

    return null;
  }

  private @Nullable Property processDecoratedProperties(@Nullable Processor<? super Property> filter) {
    // look at @property decorators
    final MultiMap<String, PyFunction> grouped = new MultiMap<>();
    // group suitable same-named methods, each group defines a property
    for (PyFunction method : getMethods()) {
      grouped.putValue(method.getName(), method);
    }
    for (Map.Entry<String, Collection<PyFunction>> entry : grouped.entrySet()) {
      Maybe<PyCallable> getter = NONE;
      Maybe<PyCallable> setter = NONE;
      Maybe<PyCallable> deleter = NONE;
      final String decoratorName = entry.getKey();
      for (PyFunction method : entry.getValue()) {
        final PyDecoratorList decoratorList = method.getDecoratorList();
        if (decoratorList != null) {
          for (PyDecorator deco : decoratorList.getDecorators()) {
            TypeEvalContext context = TypeEvalContext.codeInsightFallback(getProject());
            PyKnownDecorators knownDecorators = PyKnownDecoratorUtil.knownDecoratorsOf(deco, context);
            if (knownDecorators.hasTrait(PyKnownDecorator::isMutableProperty)) {
              getter = new Maybe<>(method);
              setter = new Maybe<>(method);
              deleter = new Maybe<>(method);
            }
            else if (knownDecorators.hasTrait(PyKnownDecorator::isProperty)) {
              getter = new Maybe<>(method);
            }

            final QualifiedName qname = deco.getQualifiedName();
            if (qname != null) {
              if (qname.matches(decoratorName, PyNames.GETTER)) {
                getter = new Maybe<>(method);
              }
              else if (qname.matches(decoratorName, PyNames.SETTER)) {
                setter = new Maybe<>(method);
              }
              else if (qname.matches(decoratorName, PyNames.DELETER)) {
                deleter = new Maybe<>(method);
              }
            }
          }
        }
        if (getter != NONE && setter != NONE && deleter != NONE) break; // can't improve
      }
      if (getter != NONE || setter != NONE || deleter != NONE) {
        final PropertyImpl prop = new PropertyImpl(decoratorName, getter, setter, deleter, null, null);
        if (filter == null || filter.process(prop)) return prop;
      }
    }
    return null;
  }

  private Maybe<PyCallable> fromPacked(Maybe<String> maybeName) {
    if (maybeName.isDefined()) {
      final String value = maybeName.value();
      if (value == null || PyNames.NONE.equals(value)) {
        return NONE;
      }
      PyFunction method = findMethodByName(value, true, null);
      if (method != null) return new Maybe<>(method);
    }
    return UNKNOWN_CALL;
  }

  private @Nullable Property processStubProperties(@Nullable Processor<? super Property> filter) {
    final PyClassStub stub = getStub();
    if (stub != null) {
      for (StubElement<?> subStub : getVersionSpecificChildrenStubs(stub)) {
        if (subStub.getElementType() == PyElementTypes.TARGET_EXPRESSION) {
          final PyTargetExpressionStub targetStub = (PyTargetExpressionStub)subStub;
          final PropertyStubStorage prop = targetStub.getCustomStub(PropertyStubStorage.class);
          if (prop != null) {
            final Maybe<PyCallable> getter = fromPacked(prop.getGetter());
            final Maybe<PyCallable> setter = fromPacked(prop.getSetter());
            final Maybe<PyCallable> deleter = fromPacked(prop.getDeleter());
            final String doc = prop.getDoc();
            if (getter != NONE || setter != NONE || deleter != NONE) {
              final PropertyImpl property = new PropertyImpl(targetStub.getName(), getter, setter, deleter, doc, targetStub.getPsi());
              if (filter == null || filter.process(property)) return property;
            }
          }
        }
      }
    }
    return null;
  }

  @Override
  public @Nullable Property findProperty(@NotNull String name, boolean inherited, @Nullable TypeEvalContext context) {
    initLocalProperties();

    final Property property = myLocalPropertyCache.get(name);
    if (property != null) {
      return property;
    }

    if (getOwnMemberNames().contains(name)) {
      return null;
    }

    if (inherited) {
      for (PyClass cls : getAncestorClasses(context)) {
        final Property ancestorProperty = cls.findProperty(name, false, context);
        if (ancestorProperty != null) {
          return ancestorProperty;
        }
      }
    }

    return null;
  }

  /** Own method, class attribute and slot names. Such a name hides a property of an ancestor. */
  private @NotNull Set<String> getOwnMemberNames() {
    // A level change and the load of the tree change the names without actual PSI change
    LanguageLevel level = getEffectiveLanguageLevelOfFile();
    boolean fromStub = getStub() != null;
    OwnMemberNames ownMemberNames = myOwnMemberNames;
    if (ownMemberNames == null || ownMemberNames.level() != level ||
        ownMemberNames.fromStub() != fromStub) {
      Set<String> names = new HashSet<>();
      for (PyFunction method : getMethods()) {
        ContainerUtil.addIfNotNull(names, method.getName());
      }
      for (PyTargetExpression attribute : getClassAttributes()) {
        ContainerUtil.addIfNotNull(names, attribute.getName());
      }
      names.addAll(ContainerUtil.notNullize(getOwnSlots()));
      ownMemberNames = new OwnMemberNames(level, fromStub, names);
      myOwnMemberNames = ownMemberNames;
    }
    return ownMemberNames.names();
  }

  @Override
  public @Nullable Property findPropertyByCallable(PyCallable callable) {
    initLocalProperties();

    for (Property property : myLocalPropertyCache.values()) {
      if (property.getGetter().valueOrNull() == callable ||
          property.getSetter().valueOrNull() == callable ||
          property.getDeleter().valueOrNull() == callable) {
        return property;
      }
    }

    return null;
  }

  private synchronized void initLocalProperties() {
    if (myLocalPropertyCache == null) {
      final Map<String, Property> result = new HashMap<>();

      processProperties(
        property -> {
          result.put(property.getName(), property);
          return false;
        },
        false
      );

      myLocalPropertyCache = result;
    }
  }

  @Override
  public @Nullable Property scanProperties(Processor<? super Property> filter, boolean inherited) {
    return processProperties(filter, inherited);
  }

  private @Nullable Property processProperties(@Nullable Processor<? super Property> filter, boolean inherited) {
    PyPsiUtils.assertValid(this);

    final Property local = processPropertiesInClass(filter);
    if (local != null) {
      return local;
    }

    if (inherited) {
      for (PyClass cls : getAncestorClasses(null)) {
        final Property property = ((PyClassImpl)cls).processPropertiesInClass(filter);
        if (property != null) {
          return property;
        }
      }
    }

    return null;
  }

  private static final class PropertyImpl extends PropertyBunch<PyCallable> implements Property {
    private final String myName;

    private PropertyImpl(String name,
                         Maybe<PyCallable> getter,
                         Maybe<PyCallable> setter,
                         Maybe<PyCallable> deleter,
                         String doc,
                         PyTargetExpression site) {
      myName = name;
      myDeleter = deleter;
      myGetter = getter;
      mySetter = setter;
      myDoc = doc;
      mySite = site;
    }

    @Override
    public @NotNull Maybe<PyCallable> getGetter() {
      return filterNonStubExpression(myGetter);
    }

    @Override
    public @NotNull Maybe<PyCallable> getSetter() {
      return filterNonStubExpression(mySetter);
    }

    @Override
    public @NotNull Maybe<PyCallable> getDeleter() {
      return filterNonStubExpression(myDeleter);
    }

    @Override
    public String getName() {
      return myName;
    }

    @Override
    public @Nullable PyTargetExpression getDefinitionSite() {
      return mySite;
    }

    @Override
    public @NotNull Maybe<PyCallable> getByDirection(@NotNull AccessDirection direction) {
      return switch (direction) {
        case READ -> getGetter();
        case WRITE -> getSetter();
        case DELETE -> getDeleter();
      };
    }

    @Override
    public @Nullable PyType getType(@NotNull PyClassType receiverType, @NotNull TypeEvalContext context) {
      if (mySite instanceof PyTargetExpressionImpl targetExpression) {
        final PyType targetDocStringType = targetExpression.getTypeFromDocString();
        if (targetDocStringType != null) {
          return targetDocStringType;
        }
      }
      if (!myGetter.isDefined()) {
        return PyAnyType.getAny();
      }
      final PyCallable callable = myGetter.value();
      if (callable != null) {
        // Ignore return types of non stub-based elements if we are not allowed to use AST
        if (!(callable instanceof StubBasedPsiElement) && !context.maySwitchToAST(callable)) {
          return PyAnyType.getAny();
        }
        RatedResolveResult resolvedCallable = new RatedResolveResult(RatedResolveResult.RATE_NORMAL, callable);
        final PyType getterType = PyTypeUtil.getTypeOfBoundMember(receiverType, List.of(resolvedCallable), context);
        return PyCallExpressionHelper.getCallType(getterType, List.of(), context);
      }
      return PyAnyType.getUnknown();
    }

    @Override
    protected @NotNull Maybe<PyCallable> translate(@Nullable PyExpression expr) {
      if (expr == null || expr instanceof PyNoneLiteralExpression) {
        return NONE;
      }
      if (expr instanceof PyCallable callable) {
        return new Maybe<>(callable);
      }
      final PsiReference ref = expr.getReference();
      if (ref != null) {
        PsiElement something = ref.resolve();
        if (something instanceof PyCallable callable) {
          return new Maybe<>(callable);
        }
      }
      return NONE;
    }

    private static @NotNull Maybe<PyCallable> filterNonStubExpression(@NotNull Maybe<PyCallable> maybeCallable) {
      final PyCallable callable = maybeCallable.valueOrNull();
      if (callable != null) {
        if (!(callable instanceof StubBasedPsiElement)) {
          return UNKNOWN_CALL;
        }
      }
      return maybeCallable;
    }

    @Override
    public String toString() {
      return "property(" + myGetter + ", " + mySetter + ", " + myDeleter + ", " + myDoc + ")";
    }

    public static @Nullable PropertyImpl fromTarget(PyTargetExpression target) {
      PyExpression expr = target.findAssignedValue();
      final PropertyImpl prop = new PropertyImpl(target.getName(), null, null, null, null, target);
      final boolean success = fillFromCall(expr, prop);
      return success ? prop : null;
    }
  }

  @Override
  public boolean visitMethods(Processor<? super PyFunction> processor, boolean inherited, final @Nullable TypeEvalContext context) {
    if (!ContainerUtil.process(getMethods(), processor)) return false;
    if (inherited) {
      for (PyClass ancestor : getAncestorClasses(context)) {
        if (!ancestor.visitMethods(processor, false, context)) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean visitImplementationMethods(PyClass self, Processor<? super PyFunction> proc, @Nullable TypeEvalContext context) {
    if (!ContainerUtil.process(self.getMethods(), proc)) return false;
    for (PyClass ancestor : self.getAncestorClasses(context)) {
      var implementation = PyiUtil.getOriginalElementOrLeaveAsIs(ancestor, PyClass.class);
      if (!visitImplementationMethods(implementation, proc, context)) {
        return false;
      }
    }
    return true;
  }

  public boolean visitNestedClasses(Processor<? super PyClass> processor, boolean inherited) {
    PyClass[] nestedClasses = getNestedClasses();
    if (!ContainerUtil.process(nestedClasses, processor)) return false;
    if (inherited) {
      for (PyClass ancestor : getAncestorClasses(null)) {
        if (!((PyClassImpl)ancestor).visitNestedClasses(processor, false)) {
          return false;
        }
      }
    }
    return true;
  }

  @Override
  public boolean visitClassAttributes(Processor<? super PyTargetExpression> processor,
                                      boolean inherited,
                                      final @Nullable TypeEvalContext context) {
    List<PyTargetExpression> methods = getClassAttributes();
    if (!ContainerUtil.process(methods, processor)) return false;
    if (inherited) {
      for (PyClass ancestor : getAncestorClasses(context)) {
        if (!ancestor.visitClassAttributes(processor, false, context)) {
          return false;
        }
      }
    }
    return true;
    // NOTE: sorry, not enough metaprogramming to generalize visitMethods and visitClassAttributes
  }

  @Override
  public final @NotNull List<PyTargetExpression> getClassAttributesInherited(final @NotNull TypeEvalContext context) {
    final MyAttributesCollector attributesCollector = new MyAttributesCollector();
    visitClassAttributes(attributesCollector, true, context);
    return attributesCollector.getAttributes();
  }

  @Override
  public @NotNull List<PyTargetExpression> getClassAttributes() {
    final List<PyTargetExpression> result = new ArrayList<>();
    PyClassStub stub = getStub();
    if (stub != null) {
      for (StubElement<?> element : getVersionSpecificChildrenStubs(stub)) {
        if (element.getElementType() == PyElementTypes.TARGET_EXPRESSION) {
          result.add((PyTargetExpression)element.getPsi());
        }
      }
    }
    else {
      getStatementList().acceptChildren(
        new PyTypeCheckedTopLevelElementVisitor(getEffectiveLanguageLevelOfFile()) {
          @Override
          protected void checkAddElement(PsiElement psiElement) {
            if (psiElement instanceof PyAssignmentStatement assignmentStatement) {
              final PyExpression[] targets = assignmentStatement.getTargets();
              for (PyExpression target : targets) {
                if (target instanceof PyTargetExpression targetExpression) {
                  result.add(targetExpression);
                }
              }
            }
            else if (psiElement instanceof PyTypeDeclarationStatement statement) {
              final PyExpression target = statement.getTarget();
              if (target instanceof PyTargetExpression targetExpression) {
                result.add(targetExpression);
              }
            }
          }
        });
    }
    return result;
  }

  @Override
  public PyTargetExpression findClassAttribute(@NotNull String name, boolean inherited, TypeEvalContext context) {
    final NameFinder<PyTargetExpression> processor = new NameFinder<>(notNullizeContext(context), name);
    visitClassAttributes(processor, inherited, context);
    return processor.getResult();
  }

  @Override
  public @NotNull List<PyTargetExpression> getInstanceAttributes() {
    List<PyTargetExpression> attributes = myInstanceAttributes;
    if (attributes != null) {
      return attributes;
    }
    attributes = collectInstanceAttributes(Collections.emptyMap());
    myInstanceAttributes = attributes;
    return attributes;
  }

  @Override
  public @Nullable PyTargetExpression findInstanceAttribute(String name, boolean inherited) {
    final List<PyTargetExpression> instanceAttributes = getInstanceAttributes();
    for (PyTargetExpression instanceAttribute : instanceAttributes) {
      if (name.equals(instanceAttribute.getReferencedName())) {
        return instanceAttribute;
      }
    }
    if (inherited) {
      for (PyClass ancestor : getAncestorClasses(null)) {
        final PyTargetExpression attribute = ancestor.findInstanceAttribute(name, false);
        if (attribute != null) {
          return attribute;
        }
      }
    }
    return null;
  }

  private @NotNull List<PyTargetExpression> getFallbackInstanceAttributes() {
    List<PyTargetExpression> attributes = myFallbackInstanceAttributes;
    if (attributes != null) {
      return attributes;
    }
    Map<String, ScopeOwner> scopesToSkip = StreamEx.of(getInstanceAttributes())
      .filter(e -> e.getName() != null)
      .mapToEntry(e -> e.getName(), e -> ScopeUtil.getScopeOwner(e))
      .distinctKeys()
      .toMap();
    attributes = collectInstanceAttributes(scopesToSkip);
    myFallbackInstanceAttributes = attributes;
    return attributes;
  }

  private @NotNull List<PyTargetExpression> collectInstanceAttributes(@NotNull Map<String, ScopeOwner> scopesToSkip) {
    MultiMap<String, PyTargetExpression> result = new MultiMap<>();
    collectAttributesInConstructors(result, scopesToSkip);
    final PyFunction[] methods = getMethods();
    for (PyFunction method : methods) {
      collectInstanceAttributes(method, result, result.keySet(), scopesToSkip);
    }
    return new ArrayList<>(result.values());
  }

  private void collectAttributesInConstructors(@NotNull MultiMap<String, PyTargetExpression> result,
                                               @NotNull Map<String, ScopeOwner> scopesToSkip) {
    PyFunction newMethod = findMethodByName(PyNames.NEW, false, null);
    if (newMethod != null) {
      for (PyTargetExpression target : getTargetExpressions(newMethod)) {
        String name = target.getName();
        if (scopesToSkip.get(name) != newMethod) {
          result.putValue(name, target);
        }
      }
    }
    PyFunction initMethod = findMethodByName(PyNames.INIT, false, null);
    if (initMethod != null) {
      collectInstanceAttributes(initMethod, result, emptySet(), scopesToSkip);
    }
  }

  public static void collectInstanceAttributes(@NotNull PyFunction method, final @NotNull MultiMap<String, PyTargetExpression> result) {
    collectInstanceAttributes(method, result, emptySet(), Collections.emptyMap());
  }

  /**
   * @deprecated Use collectInstanceAttributes(com.jetbrains.python.psi.PyFunction, com.intellij.util.containers.MultiMap)
   */
  @Deprecated
  public static void collectInstanceAttributes(@NotNull PyFunction method, final @NotNull Map<String, PyTargetExpression> result) {
    MultiMap<String, PyTargetExpression> localResult = new MultiMap<>();
    collectInstanceAttributes(method, localResult, emptySet(), Collections.emptyMap());
    for (Map.Entry<String, Collection<PyTargetExpression>> entry : localResult.entrySet()) {
      result.put(entry.getKey(), ContainerUtil.getFirstItem(entry.getValue()));
    }
  }

  private static void collectInstanceAttributes(@NotNull PyFunction method,
                                                final @NotNull MultiMap<String, PyTargetExpression> result,
                                                @NotNull Set<String> namesToSkip,
                                                @NotNull Map<String, ScopeOwner> scopesToSkip) {
    final PyParameter[] params = method.getParameterList().getParameters();
    if (params.length == 0) {
      return;
    }
    for (PyTargetExpression target : getTargetExpressions(method)) {
      String name = target.getName();
      if (!namesToSkip.contains(name) &&
          scopesToSkip.get(name) != method &&
          PyUtil.isInstanceAttribute(target)) {
        result.putValue(name, target);
      }
    }
  }

  private static @NotNull List<PyTargetExpression> getTargetExpressions(@NotNull PyFunction function) {
    final PyFunctionStub stub = function.getStub();
    if (stub != null) {
      return Arrays.asList(stub.getChildrenByType(PyElementTypes.TARGET_EXPRESSION, PyTargetExpression.EMPTY_ARRAY));
    }
    else {
      final List<PyTargetExpression> result = new ArrayList<>();
      var stack = new ArrayDeque<PsiElement>();
      stack.push(function.getStatementList());
      while (!stack.isEmpty()) {
        var element = stack.pop();
        if (element instanceof PyClass || element instanceof PyExpression) {
          continue;
        }
        if (element instanceof PyAssignmentStatement assignment) {
          for (PyExpression expression : assignment.getTargets()) {
            if (expression instanceof PyTargetExpression targetExpression) {
              result.add(targetExpression);
            }
          }
          continue;
        }
        if (element instanceof PyTypeDeclarationStatement declaration) {
          if (declaration.getTarget() instanceof PyTargetExpression expression) {
            result.add(expression);
          }
          continue;
        }
        if (element instanceof PyWithStatement withStatement) {
          for (PyWithItem item : withStatement.getWithItems()) {
            if (item.getTarget() instanceof PyTargetExpression expression) {
              result.add(expression);
            }
          }
        }
        for (var child = element.getLastChild(); child != null; child = child.getPrevSibling()) {
          stack.push(child);
        }
      }
      return result;
    }
  }

  @Override
  public boolean isNewStyleClass(@Nullable TypeEvalContext context) {
    if (context == null) {
      return calculateNewStyleClass(null);
    }
    return context.cacheReturn(NEW_STYLE_CLASS_CACHE_KEY, this, true, () -> calculateNewStyleClass(context));
  }

  private boolean calculateNewStyleClass(@Nullable TypeEvalContext context) {
    final PsiFile containingFile = getContainingFile();
    if (containingFile instanceof PyFile pyFile && pyFile.getLanguageLevel().isPy3K()) {
      return true;
    }
    final PyClass objClass = PyBuiltinCache.getInstance(this).getClass(PyNames.OBJECT);
    if (this == objClass) return true; // a rare but possible case
    if (hasNewStyleMetaClass(this)) return true;
    for (PyClassLikeType type : getOldStyleAncestorTypes(notNullizeContext(context))) {
      if (type == null) {
        // unknown, assume new-style class
        return true;
      }
      if (type instanceof PyClassType classType) {
        final PyClass pyClass = classType.getPyClass();
        if (pyClass == objClass || hasNewStyleMetaClass(pyClass)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean hasNewStyleMetaClass(PyClass pyClass) {
    final PsiFile containingFile = pyClass.getContainingFile();
    if (containingFile instanceof PyFile pyFile) {
      final PsiElement element = findFileLevelMetaclass(pyFile);
      if (element instanceof PyTargetExpression targetExpression) {
        final QualifiedName qName = targetExpression.getAssignedQName();
        if (qName != null && qName.matches("type")) {
          return true;
        }
      }
    }
    if (pyClass.findClassAttribute(PyNames.DUNDER_METACLASS, false, null) != null) {
      return true;
    }
    return false;
  }

  @Override
  public boolean processClassLevelDeclarations(@NotNull PsiScopeProcessor processor) {
    final PyClassStub stub = getStub();
    if (stub != null) {
      for (StubElement<?> child : getVersionSpecificChildrenStubs(stub)) {
        if (!processor.execute(child.getPsi(), ResolveState.initial())) {
          return false;
        }
      }
    }
    else {
      // A processor with an owner stops at the first element of another owner, so it needs the full walk
      String name = processor instanceof PyResolveProcessor resolveProcessor && resolveProcessor.getOwner() == null
                          ? resolveProcessor.getName()
                          : null;
      PyResolveUtil.scopeCrawlUp(processor, this, name, this);
    }
    return true;
  }

  private @NotNull Iterable<@NotNull StubElement<?>> getVersionSpecificChildrenStubs(@NotNull PyClassStub stub) {
    return PyVersionSpecificStubBaseKt.getChildrenStubs(stub, getEffectiveLanguageLevelOfFile());
  }

  private @NotNull LanguageLevel getEffectiveLanguageLevelOfFile() {
    final PsiFile file = getContainingFile();
    return file instanceof PyFileImpl pyFile ? pyFile.getEffectiveLanguageLevel() : PyLanguageFacadeKt.getEffectiveLanguageLevel(file);
  }

  @Override
  public boolean processClassObjectAttributes(@NotNull PsiScopeProcessor processor, @Nullable PsiElement location) {
    if (!processClassLevelDeclarations(processor)) return false;
    PyFunction containingMethod = PsiTreeUtil.getStubOrPsiParentOfType(location, PyFunction.class);
    PyClass containingClass = containingMethod != null ? containingMethod.getContainingClass() : null;
    boolean isClassMethod = containingMethod != null && containingMethod.getModifier() == Modifier.CLASSMETHOD;
    List<PyTargetExpression> allClassAttributes = getClassAttributesDefinedInClassMethods();
    List<PyTargetExpression> prioritizedClassAttrs;
    if (isClassMethod && containingClass != null && CompletionUtilCoreImpl.getOriginalElement(containingClass) == this) {
      List<PyTargetExpression> sameMethodClassAttrs = ContainerUtil.filter(allClassAttributes,
                                                                           attr -> ScopeUtil.getScopeOwner(attr) == containingMethod);
      List<PyTargetExpression> otherMethodClassAttrs = ContainerUtil.filter(allClassAttributes,
                                                                            attr -> ScopeUtil.getScopeOwner(attr) != containingMethod);
      prioritizedClassAttrs = ContainerUtil.concat(sameMethodClassAttrs, otherMethodClassAttrs);
    }
    else {
      prioritizedClassAttrs = allClassAttributes;
    }
    for (PyTargetExpression target : prioritizedClassAttrs) {
      if (!processor.execute(target, ResolveState.initial())) {
        return false;
      }
    }
    return true;
  }

  private @NotNull List<PyTargetExpression> getClassAttributesDefinedInClassMethods() {
    List<PyTargetExpression> classAttrs = myClassAttributesFromClassMethods;
    if (classAttrs == null) {
      classAttrs = new ArrayList<>();
      for (PyFunction method : getMethods()) {
        if (method.getModifier() == Modifier.CLASSMETHOD) {
          for (PyTargetExpression target : getTargetExpressions(method)) {
            if (PyUtil.isInstanceAttribute(target)) {
              classAttrs.add(target);
            }
          }
        }
      }
      myClassAttributesFromClassMethods = classAttrs;
    }
    return classAttrs;
  }

  @Override
  public boolean processInstanceLevelDeclarations(@NotNull PsiScopeProcessor processor, @Nullable PsiElement location) {
    for (PyTargetExpression expr : getInstanceAttributes()) {
      if (!processor.execute(expr, ResolveState.initial())) return false;
    }
    for (PyTargetExpression expr : getFallbackInstanceAttributes()) {
      if (!processor.execute(expr, ResolveState.initial())) return false;
    }
    return true;
  }

  @Override
  public int getTextOffset() {
    final ASTNode name = getNameNode();
    return name != null ? name.getStartOffset() : super.getTextOffset();
  }

  @Override
  public String getDocStringValue() {
    final PyClassStub stub = getStub();
    if (stub != null) {
      return stub.getDocString();
    }
    return PyClass.super.getDocStringValue();
  }

  @Override
  public @Nullable String getDeprecationMessage() {
    PyClassStub stub = getStub();
    if (stub != null) {
      return stub.getDeprecationMessage();
    }
    return extractDeprecationMessageFromDecorator(this);
  }

  @Override
  public @Nullable StructuredDocString getStructuredDocString() {
    return DocStringUtil.getStructuredDocString(this);
  }

  @Override
  public String toString() {
    return "PyClass: " + getName();
  }

  @Override
  public void subtreeChanged() {
    super.subtreeChanged();
    ControlFlowCache.clear(this);
    myInstanceAttributes = null;
    myFallbackInstanceAttributes = null;
    myClassAttributesFromClassMethods = null;
    myLocalPropertyCache = null;
    myMethods = null;
    myOwnMemberNames = null;
  }

  @Override
  public @NotNull SearchScope getUseScope() {
    final ScopeOwner scopeOwner = ScopeUtil.getScopeOwner(this);
    if (scopeOwner instanceof PyFunction) {
      return new LocalSearchScope(scopeOwner);
    }
    return super.getUseScope();
  }

  @Override
  public @NotNull List<PyClassLikeType> getSuperClassTypes(final @NotNull TypeEvalContext context) {
    return context.cacheReturn(
      SUPER_CLASS_TYPES_CACHE_KEY, this, Collections.singletonList(null), () -> doGetSuperClassTypes(context)
    );
  }

  private @NotNull List<@Nullable PyClassLikeType> doGetSuperClassTypes(@NotNull TypeEvalContext context) {
    final List<PyClassLikeType> result = new ArrayList<>();

    // In some cases stub may not provide all information, so we use stubs only if AST access is disabled
    if (context.maySwitchToAST(this)) {
      fillSuperClassesSwitchingToAst(context, result);
    }
    else {
      fillSuperClassesNoSwitchToAst(context, getStub(), result);
    }

    PyPsiUtils.assertValid(this);
    if (result.isEmpty()) {
      return Optional
        .ofNullable(getImplicitSuper())
        .map(Collections::singletonList)
        .orElse(Collections.emptyList());
    }

    return result;
  }

  private void fillSuperClassesSwitchingToAst(@NotNull TypeEvalContext context, List<@Nullable PyClassLikeType> result) {
    for (PyExpression expression : getUnfoldedSuperClassExpressions(this)) {
      final PyType type = context.getType(expression);
      PyClassLikeType classLikeType = null;
      if (type instanceof PyClassLikeType clt) {
        classLikeType = clt;
      }
      else {
        final PyReferenceExpression referenceExpr = as(expression, PyReferenceExpression.class);
        final PsiElement resolved;
        if (referenceExpr != null) {
          resolved = referenceExpr.followAssignmentsChain(PyResolveContext.defaultContext(context)).getElement();
        }
        else {
          final PsiReference ref = expression.getReference();
          resolved = ref != null ? ref.resolve() : null;
        }
        if (resolved instanceof PyClass resolvedClass) {
          final PyType resolvedType = context.getType(resolvedClass);
          if (resolvedType instanceof PyClassLikeType resolvedClassType) {
            classLikeType = resolvedClassType;
          }
        }
      }
      result.add(classLikeType);
    }
  }

  private void fillSuperClassesNoSwitchToAst(final @NotNull TypeEvalContext context,
                                             final @Nullable PyClassStub stub,
                                             final @NotNull List<? super PyClassLikeType> result) {
    final Map<QualifiedName, QualifiedName> superClasses = stub != null
                                                           ? stub.getSuperClasses()
                                                           : PyClassElementType.getSuperClassQNames(this);

    final PsiFile file = getContainingFile();
    if (file instanceof PyFile pyFile) {
      for (QualifiedName name : superClasses.keySet()) {
        result.add(name != null ? classTypeFromQName(name, pyFile, context) : null);
      }
    }
  }

  private @Nullable PyClassLikeType getImplicitSuper() {
    final PyBuiltinCache builtinCache = PyBuiltinCache.getInstance(this);
    final PyClassType objectType = builtinCache.getObjectType();

    if (objectType != null && this == objectType.getPyClass()) {
      return null;
    }

    if (LanguageLevel.forElement(this).isPython2() && getMetaClassQName() == null && !hasNewStyleMetaClass(this)) {
      return null;
    }

    return objectType == null ? null : objectType.toClass();
  }

  @Override
  public @NotNull List<PyClassLikeType> getAncestorTypes(final @NotNull TypeEvalContext context) {
    return ContainerUtil.filter(getAncestorTypesWithMetaClassInstances(context), type ->
      type == null || type.isDefinition()
    );
  }

  private @NotNull List<PyClassLikeType> getAncestorTypesWithMetaClassInstances(@NotNull TypeEvalContext context) {
    return context.cacheReturn(
      ANCESTOR_TYPES_CACHE_KEY, this, Collections.singletonList(null), () -> computeAncestorTypesWithMetaClassInstances(context)
    );
  }

  private @NotNull List<PyClassLikeType> computeAncestorTypesWithMetaClassInstances(@NotNull TypeEvalContext context) {
    List<PyClassLikeType> ancestorTypes;
    if (isNewStyleClass(context)) {
      try {
        ancestorTypes = getMROAncestorTypes(context);
      }
      catch (final MROException ignored) {
        ancestorTypes = getOldStyleAncestorTypes(context);
        boolean hasUnresolvedAncestorTypes = false;
        for (PyClassLikeType type : ancestorTypes) {
          if (type == null) {
            hasUnresolvedAncestorTypes = true;
            break;
          }
        }
        if (!hasUnresolvedAncestorTypes) {
          ancestorTypes = Collections.singletonList(null);
        }
      }
    }
    else {
      ancestorTypes = getOldStyleAncestorTypes(context);
    }
    return ancestorTypes;
  }

  @Override
  public @Nullable PyType getMetaClassType(@NotNull TypeEvalContext context) {
    return getOwnMetaClassType(context);
  }

  private @Nullable PyType getOwnMetaClassType(@NotNull TypeEvalContext context) {
    PyPsiUtils.assertValid(this);
    if (context.maySwitchToAST(this)) {
      final PyExpression expression = getMetaClassExpression();
      if (expression != null) {
        final PyType type = context.getType(expression);
        if (type != null) {
          return type;
        }
      }
    }
    else {
      final QualifiedName name = getMetaClassQName();
      final PsiFile file = getContainingFile();
      if (file instanceof PyFile pyFile) {
        if (name != null) {
          return classTypeFromQName(name, pyFile, context);
        }
      }
    }
    final LanguageLevel level = LanguageLevel.forElement(this);
    if (level.isPython2()) {
      final PsiFile file = getContainingFile();
      if (file instanceof PyFile pyFile) {
        final PsiElement element = findFileLevelMetaclass(pyFile);
        if (element instanceof PyTypedElement typedElement) {
          return context.getType(typedElement);
        }
      }
    }
    return null;
  }

  private static @Nullable PsiElement findFileLevelMetaclass(@NotNull PyFile file) {
    return ContainerUtil.getLastItem(PyUtil.filterTopPriorityElements(file.multiResolveName(PyNames.DUNDER_METACLASS)));
  }

  @Override
  public @Nullable PyClassLikeType getMetaClassType(boolean inherited, @NotNull TypeEvalContext context) {
    if (!inherited) {
      return as(getOwnMetaClassType(context), PyClassLikeType.class);
    }
    final List<PyClassLikeType> metaClassTypes = getAllPossibleMetaClassTypes(context);
    final PyClassLikeType mostDerivedMeta = getMostDerivedClassType(metaClassTypes, context);
    final PyClassLikeType protocolMeta = getProtocolMetaClassType(context);
    if (protocolMeta != null && (mostDerivedMeta != null || metaClassTypes.isEmpty())) {
      final PyClassLikeType mostDerivedWithProtocolMeta =
        getMostDerivedClassType(ContainerUtil.append(metaClassTypes, protocolMeta), context);
      if (mostDerivedWithProtocolMeta != null) {
        return mostDerivedWithProtocolMeta;
      }
    }
    return mostDerivedMeta != null ? mostDerivedMeta : PyBuiltinCache.getInstance(this).getObjectType("type");
  }

  /**
   * Returns {@code typing._ProtocolMeta}, the runtime metaclass of {@code typing.Protocol}, if this class inherits a protocol.
   * <p>
   * The stubs declare {@code Protocol} as a special form with no metaclass. The caller drops this metaclass when it conflicts with
   * another metaclass of the class. The search for the protocol does not go through a {@code builtins} class. The stubs of
   * {@code str}, {@code list} and other built-in classes inherit protocols that the runtime classes do not inherit.
   */
  private @Nullable PyClassLikeType getProtocolMetaClassType(@NotNull TypeEvalContext context) {
    return context.cacheReturn(PROTOCOL_META_CLASS_TYPE_CACHE_KEY, this, null, () -> {
      if (!inheritsProtocolOutsideBuiltins(context)) {
        return null;
      }
      final PyClass protocolMetaClass =
        PyPsiFacade.getInstance(getProject()).createClassByQName(PyTypingTypeProvider.PROTOCOL_META, this);
      return protocolMetaClass != null ? protocolMetaClass.getType(context) : null;
    });
  }

  private boolean inheritsProtocolOutsideBuiltins(@NotNull TypeEvalContext context) {
    final PyBuiltinCache builtinCache = PyBuiltinCache.getInstance(this);
    final Set<PyClass> visited = new HashSet<>();
    final Deque<PyClass> toVisit = new ArrayDeque<>();
    toVisit.push(this);
    while (!toVisit.isEmpty()) {
      final PyClass cls = toVisit.pop();
      if (!visited.add(cls) || builtinCache.isBuiltin(cls)) {
        continue;
      }
      for (PyClassLikeType superClassType : cls.getSuperClassTypes(context)) {
        if (superClassType instanceof PyCustomType && PyTypingTypeProvider.PROTOCOL.equals(superClassType.getClassQName())) {
          return true;
        }
        if (superClassType instanceof PyClassType classType) {
          toVisit.push(classType.getPyClass());
        }
      }
    }
    return false;
  }

  private static @Nullable PyClassLikeType getMostDerivedClassType(@NotNull List<@NotNull PyClassLikeType> classTypes,
                                                                   @NotNull TypeEvalContext context) {
    if (classTypes.isEmpty()) {
      return null;
    }
    try {
      return classTypes
        .stream()
        .max(
          (t1, t2) -> {
            if (Objects.equals(t1, t2)) {
              return 0;
            }
            else if (t1.getAncestorTypes(context).contains(t2)) {
              return 1;
            }
            else if (t2.getAncestorTypes(context).contains(t1)) {
              return -1;
            }
            else {
              throw new NotDerivedClassTypeException();
            }
          }
        )
        .orElse(null);
    }
    catch (NotDerivedClassTypeException ignored) {
      return null;
    }
  }

  private static final class NotDerivedClassTypeException extends RuntimeException {
  }

  private @NotNull List<@NotNull PyClassLikeType> getAllPossibleMetaClassTypes(@NotNull TypeEvalContext context) {
    final List<PyClassLikeType> results = new ArrayList<>();
    final PyClassLikeType ownMeta = getMetaClassType(false, context);
    if (ownMeta != null) {
      results.add(ownMeta);
    }
    for (PyClassLikeType ancestor : getAncestorTypesWithMetaClassInstances(context)) {
      if (ancestor != null) {
        if (!ancestor.isDefinition()) {
          results.add(ancestor.toClass());
        }
        else {
          final PyClassLikeType ancestorMeta = ancestor.getMetaClassType(context, false);
          if (ancestorMeta != null) {
            results.add(ancestorMeta);
          }
        }
      }
    }
    return results;
  }


  private @Nullable QualifiedName getMetaClassQName() {
    final PyClassStub stub = getStub();
    return stub != null ? stub.getMetaClass() : PyPsiUtils.asQualifiedName(getMetaClassExpression());
  }

  @Override
  public @Nullable PyExpression getMetaClassExpression() {
    final LanguageLevel level = LanguageLevel.forElement(this);
    if (!level.isPython2()) {
      // Requires AST access
      for (PyExpression expression : getSuperClassExpressions()) {
        if (expression instanceof PyKeywordArgument argument) {
          if (PyNames.METACLASS.equals(argument.getKeyword())) {
            return argument.getValueExpression();
          }
        }
      }
    }
    else {
      final PyTargetExpression attribute = findClassAttribute(PyNames.DUNDER_METACLASS, false, null);
      if (attribute != null) {
        return attribute.findAssignedValue();
      }
    }

    for (PyExpression expression : getSuperClassExpressions()) {
      if (isSixWithMetaclassCall(expression)) {
        final PyExpression[] arguments = ((PyCallExpression)expression).getArguments();
        if (arguments.length != 0) {
          return arguments[0];
        }
      }
    }

    final PyDecoratorList decoratorList = getDecoratorList();
    if (decoratorList != null) {
      for (PyDecorator decorator : decoratorList.getDecorators()) {
        if (isSixAddMetaclass(decorator)) {
          final PyExpression[] arguments = decorator.getArguments();
          if (arguments.length != 0) {
            return arguments[0];
          }
        }
      }
    }

    return null;
  }

  // The stub keeps the metaclass name, so the stub builder asks for it too
  private static final StubBuildCachedValueProvider<Boolean, PyDecorator> IS_SIX_ADD_METACLASS_PROVIDER =
    new StubBuildCachedValueProvider<>("python.isSixAddMetaclass", decorator -> Result.create(
      resolvesToSixAddMetaclass(decorator),
      PsiModificationTracker.MODIFICATION_COUNT,
      PythonLanguageLevelPusher.getLevelModificationTracker()));

  private static boolean isSixAddMetaclass(@NotNull PyDecorator decorator) {
    return StubBuildCachedValuesManager.getCachedValueStubBuildOptimized(decorator, IS_SIX_ADD_METACLASS_PROVIDER);
  }

  private static boolean resolvesToSixAddMetaclass(@NotNull PyDecorator decorator) {
    PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.CLASS_DECORATOR_METACLASS_RESOLVES);
    final PyExpression callee = decorator.getCallee();

    if (callee instanceof PyReferenceExpression referenceExpression) {
      final QualifiedName sixAddMetaclass = QualifiedName.fromComponents("six", "add_metaclass");

      return PyResolveUtil.resolveImportedElementQNameLocally(referenceExpression).contains(sixAddMetaclass);
    }

    return false;
  }

  private @NotNull List<PyClassLikeType> getMROAncestorTypes(@NotNull TypeEvalContext context) throws MROException {
    PyPsiUtils.assertValid(this);
    final PyType thisType = context.getType(this);
    if (thisType instanceof PyClassLikeType classLikeType) {
      final List<PyClassLikeType> ancestorTypes = mroLinearize(classLikeType, false, context, new HashMap<>());
      if (isOverriddenMRO(ancestorTypes, context)) {
        final ArrayList<PyClassLikeType> withNull = new ArrayList<>(ancestorTypes);
        withNull.add(null);
        return withNull;
      }
      return ancestorTypes;
    }
    else {
      return Collections.emptyList();
    }
  }

  private boolean isOverriddenMRO(@NotNull List<PyClassLikeType> ancestorTypes, @NotNull TypeEvalContext context) {
    final List<PyClass> classes = new ArrayList<>();
    classes.add(this);
    for (PyClassLikeType ancestorType : ancestorTypes) {
      if (ancestorType instanceof PyClassType classType) {
        classes.add(classType.getPyClass());
      }
    }

    final PyClass typeClass = PyBuiltinCache.getInstance(this).getClass("type");

    for (PyClass cls : classes) {
      final PyType metaClassType = cls.getMetaClassType(false, context);
      if (metaClassType instanceof PyClassType classType) {
        final PyClass metaClass = classType.getPyClass();
        if (cls == metaClass) {
          return false;
        }
        final PyFunction mroMethod = metaClass.findMethodByName(PyNames.MRO, true, null);
        if (mroMethod != null) {
          final PyClass mroClass = mroMethod.getContainingClass();
          if (mroClass != null && mroClass != typeClass) {
            return true;
          }
        }
      }
    }

    return false;
  }

  private @NotNull List<PyClassLikeType> getOldStyleAncestorTypes(@NotNull TypeEvalContext context) {
    final List<PyClassLikeType> results = new ArrayList<>();
    final Deque<PyClassLikeType> toProcess = new LinkedList<>();
    final Set<PyClassLikeType> seen = new HashSet<>();
    final Set<PyClassLikeType> visited = new HashSet<>();
    final PyType thisType = context.getType(this);
    if (thisType instanceof PyClassLikeType classLikeType) {
      toProcess.add(classLikeType);
    }
    while (!toProcess.isEmpty()) {
      final PyClassLikeType currentType = toProcess.pollFirst();
      if (!visited.add(currentType)) {
        continue;
      }
      for (PyClassLikeType superType : currentType.getSuperClassTypes(context)) {
        if (superType == null || !seen.contains(superType)) {
          results.add(superType);
          seen.add(superType);
        }
        if (superType != null && !visited.contains(superType)) {
          toProcess.addLast(superType);
        }
      }
    }
    return results;
  }

  private static @Nullable PyClassLikeType classTypeFromQName(@NotNull QualifiedName qualifiedName, @NotNull PyFile containingFile,
                                                              @NotNull TypeEvalContext context) {
    final PsiElement element =
      ContainerUtil.getFirstItem(PyResolveUtil.resolveQualifiedNameInScope(qualifiedName, containingFile, context));
    if (element instanceof PyTypedElement typedElement) {
      final PyType type = context.getType(typedElement);
      if (type instanceof PyClassLikeType classLikeType) {
        return classLikeType;
      }
    }
    return null;
  }

  @Override
  public @Nullable PyClassLikeType getType(@NotNull TypeEvalContext context) {
    return as(context.getType(this), PyClassLikeType.class);
  }

  @Override
  public @Nullable PyTypeParameterList getTypeParameterList() {
    return getStubOrPsiChild(PyElementTypes.TYPE_PARAMETER_LIST, PyTypeParameterList.class);
  }

  @Override
  public @Nullable PyDecoratorList getDecoratorList() {
    return getStubOrPsiChild(PyElementTypes.DECORATOR_LIST, PyDecoratorList.class);
  }

  @ApiStatus.Experimental
  public static boolean canHaveAbstractMethods(@NotNull PyClass pyClass, @NotNull TypeEvalContext context) {
    PyClassLikeType metaClassType = pyClass.getMetaClassType(true, context);
    if (metaClassType != null && PyNames.FQN.ABC_META.equals(metaClassType.getClassQName())) {
      return true;
    }
    return pyClass.getAncestorTypes(context).stream()
      .filter(Objects::nonNull)
      .map(PyClassLikeType::getClassQName)
      .anyMatch(qName -> PyTypingTypeProvider.PROTOCOL.equals(qName) || PyTypingTypeProvider.PROTOCOL_EXT.equals(qName));
  }

  private @NotNull TypeEvalContext notNullizeContext(@Nullable TypeEvalContext context) {
    return context == null ? TypeEvalContext.codeInsightFallback(getProject()) : context;
  }

  private static final class MyAttributesCollector implements Processor<PyTargetExpression> {
    private final List<PyTargetExpression> myAttributes = new ArrayList<>();

    @Override
    public boolean process(final PyTargetExpression expression) {
      myAttributes.add(expression);
      return true;
    }

    @NotNull
    List<PyTargetExpression> getAttributes() {
      return Collections.unmodifiableList(myAttributes);
    }
  }
}
