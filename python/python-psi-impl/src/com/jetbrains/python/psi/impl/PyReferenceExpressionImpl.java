// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl;

import com.intellij.codeInsight.controlflow.ConditionalInstruction;
import com.intellij.codeInsight.controlflow.ControlFlowUtil;
import com.intellij.codeInsight.controlflow.Instruction;
import com.intellij.lang.ASTNode;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.StubBasedPsiElement;
import com.intellij.psi.impl.source.resolve.FileContextUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PythonRuntimeService;
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache;
import com.jetbrains.python.codeInsight.controlflow.PyTypeAssertionEvaluator;
import com.jetbrains.python.codeInsight.controlflow.ReadWriteInstruction;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.codeInsight.dataflow.scope.Scope;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.inspections.PyInspectionMessages.ProblemMessage;
import com.jetbrains.python.psi.AccessDirection;
import com.jetbrains.python.psi.Property;
import com.jetbrains.python.psi.PyAugAssignmentStatement;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyDocStringOwner;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyExpressionCodeFragment;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyKeywordArgument;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyStarArgument;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.references.PyImportReference;
import com.jetbrains.python.psi.impl.references.PyQualifiedReference;
import com.jetbrains.python.psi.impl.references.PyReferenceImpl;
import com.jetbrains.python.psi.resolve.ImplicitResolveResult;
import com.jetbrains.python.psi.resolve.ImportedResolveResult;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.resolve.QualifiedRatedResolveResult;
import com.jetbrains.python.psi.resolve.QualifiedResolveResult;
import com.jetbrains.python.psi.resolve.RatedResolveResult;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyCallableArgument;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.PyCallableTypeImpl;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyCompositeType;
import com.jetbrains.python.psi.types.PyDescriptorTypeUtil;
import com.jetbrains.python.psi.types.PyFunctionTypeImpl;
import com.jetbrains.python.psi.types.PyImportedModuleType;
import com.jetbrains.python.psi.types.PyInstantiableType;
import com.jetbrains.python.psi.types.PyIntersectionType;
import com.jetbrains.python.psi.types.PyLiteralType;
import com.jetbrains.python.psi.types.PyModuleType;
import com.jetbrains.python.psi.types.PyNarrowedType;
import com.jetbrains.python.psi.types.PyOverloadType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.PyTypeVarType;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.PyUnsafeUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.psi.types.TypeEvalContextImpl;
import com.jetbrains.python.pyi.PyiUtil;
import com.jetbrains.python.refactoring.PyDefUseUtil;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static com.jetbrains.python.psi.types.PyNoneTypeKt.isNoneType;
import static com.jetbrains.python.psi.types.PyTypeUtilKt.isAny;
import static com.jetbrains.python.psi.types.PyTypeUtilKt.isUnknown;

/**
 * Implements reference expression PSI.
 */
public class PyReferenceExpressionImpl extends PyElementImpl implements PyReferenceExpression {

  // PY-89956: guards against re-entrant def-use chain warming (see warmEarlierDefinitionTypes).
  private static final ThreadLocal<Boolean> ourWarmingDefUseChain = ThreadLocal.withInitial(() -> Boolean.FALSE);
  // Minimum number of earlier same-name definitions before we pre-warm their types; short chains are left untouched.
  private static final int WARM_DEF_USE_THRESHOLD = 64;
  private static final int CYCLE_FIXED_POINT_ANALYSIS_ITERATION_THRESHOLD = 5;

  private record ControlFlowTypeResult(@Nullable PyType type, boolean foundPrefixCall) {
    private ControlFlowTypeResult {
      PyAnyType.validate(type);
    }
  }

  private volatile @Nullable QualifiedName myQualifiedName = null;

  public PyReferenceExpressionImpl(@NotNull ASTNode astNode) {
    super(astNode);
  }

  @Override
  public @NotNull PsiPolyVariantReference getReference() {
    assert !(this instanceof StubBasedPsiElement);
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(getProject(), getContainingFile());
    return getReference(PyResolveContext.defaultContext(context));
  }

  @Override
  public @NotNull PsiPolyVariantReference getReference(@NotNull PyResolveContext context) {
    // Handle import reference
    final PsiElement importParent = getImportParent();
    if (importParent != null) {
      return PyImportReference.forElement(this, importParent, context);
    }

    final PyExpression qualifier = getQualifier();

    // Return special reference
    PsiPolyVariantReference ref = PythonRuntimeService.getInstance().getPydevConsoleReference(this, context);
    if (ref != null) {
      return ref;
    }

    if (qualifier != null) {
      return new PyQualifiedReference(this, context);
    }

    return new PyReferenceImpl(this, context);
  }

  private @Nullable PsiElement getImportParent() {
    return PsiTreeUtil.getParentOfType(this, PyImportElement.class, PyFromImportStatement.class);
  }

  @Override
  protected void acceptPyVisitor(PyElementVisitor pyVisitor) {
    pyVisitor.visitPyReferenceExpression(this);
  }

  @Override
  public @Nullable String getName() {
    return PyReferenceExpression.super.getName();
  }

  @Override
  public @NotNull QualifiedResolveResult followAssignmentsChain(@NotNull PyResolveContext resolveContext) {
    final List<QualifiedRatedResolveResult> resolveResults = multiFollowAssignmentsChain(resolveContext);

    return resolveResults
      .stream()
      .filter(result -> !result.isImplicit())
      .findFirst()
      .map(QualifiedResolveResult.class::cast)
      .orElseGet(
        () -> {
          final QualifiedResolveResult first = ContainerUtil.getFirstItem(resolveResults);
          return first == null ? QualifiedResolveResult.EMPTY : first;
        }
      );
  }

  @Override
  public @NotNull List<QualifiedRatedResolveResult> multiFollowAssignmentsChain(@NotNull PyResolveContext resolveContext,
                                                                                @NotNull Predicate<? super PyTargetExpression> follow) {
    final List<QualifiedRatedResolveResult> result = new ArrayList<>();
    final Queue<MultiFollowQueueNode> queue = new LinkedList<>();
    final Set<PyReferenceExpression> visited = new HashSet<>();

    queue.add(MultiFollowQueueNode.create(null, this));
    visited.add(this);
    final TypeEvalContext context = resolveContext.getTypeEvalContext();

    while (!queue.isEmpty()) {
      final MultiFollowQueueNode node = queue.remove();

      for (ResolveResult resolveResult : node.myReferenceExpression.getReference(resolveContext).multiResolve(false)) {
        final PsiElement element = resolveResult.getElement();
        if (element instanceof PyTargetExpression target && follow.test(target)) {

          final List<PsiElement> assignedFromElements = context.maySwitchToAST(target)
                                                        ? Collections.singletonList(target.findAssignedValue())
                                                        : target.multiResolveAssignedValue(resolveContext);

          for (PsiElement assignedFrom : assignedFromElements) {
            if (assignedFrom instanceof PyReferenceExpression assignedReference) {

              if (!visited.add(assignedReference)) continue;

              queue.add(MultiFollowQueueNode.create(node, assignedReference));
            }
            else if (assignedFrom != null) {
              result.add(
                new QualifiedRatedResolveResult(
                  assignedFrom,
                  node.myQualifiers,
                  resolveResult instanceof RatedResolveResult ? ((RatedResolveResult)resolveResult).getRate() : 0,
                  resolveResult instanceof ImplicitResolveResult
                )
              );
            }
          }
        }
        else if (element != null && resolveResult.isValidResult()) {
          result.add(
            new QualifiedRatedResolveResult(
              element,
              node.myQualifiers,
              resolveResult instanceof RatedResolveResult ? ((RatedResolveResult)resolveResult).getRate() : 0,
              resolveResult instanceof ImplicitResolveResult
            )
          );
        }
      }
    }

    return result;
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
    return "PyReferenceExpression: " + getReferencedName();
  }

  @Override
  public @Nullable PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    final PyType type = PyTypeProvider.EP_NAME.computeSafeIfAny(provider -> provider.getReferenceExpressionType(this, context));
    if (type != null) {
      return type;
    }

    if (getImportParent() == null) {
      if (isQualified()) {
        return getQualifiedReferenceType(this, context, null);
      }
      else {
        final PyType typeByControlFlow = getUnqualifiedReferenceTypeByControlFlow(this, context);
        if (!isUnknown(typeByControlFlow)) {
          return typeByControlFlow;
        }
      }
    }

    final PsiFile realFile = FileContextUtil.getContextFile(this);
    if (!(getContainingFile() instanceof PyExpressionCodeFragment) || (realFile != null && context.maySwitchToAST(realFile))) {
      final PyResolveContext resolveContext = PyResolveContext.defaultContext(context);
      final List<ResolveResult> resolveResults = Arrays.asList(getReference(resolveContext).multiResolve(false));
      final List<PsiElement> targets = PyUtil.filterTopPriorityElements(resolveResults);
      if (targets.isEmpty()) {
        final Ref<PyType> getAttrType = getTypeOfUnresolvedImport(resolveResults, context);
        if (getAttrType != null) {
          return getAttrType.get();
        }
      }
      return getTypeFromTargets(targets, context, this);
    }

    return PyAnyType.getAny();
  }

  public static @Nullable PyType getQualifiedReferenceType(@NotNull PyReferenceExpression refExpr,
                                                           @NotNull TypeEvalContext context,
                                                           @Nullable List<ProblemMessage> errors) {
    if (AccessDirection.of(refExpr) != AccessDirection.READ) return PyAnyType.getUnknown();

    final String attrName = refExpr.getName();
    if (attrName == null) return PyAnyType.getUnknown();

    final PyExpression qualifier = Objects.requireNonNull(refExpr.getQualifier());
    PyType qualifierType = PyLiteralType.getLiteralType(qualifier, context);
    if (qualifierType == null) {
      qualifierType = context.getType(qualifier);
    }

    // Skip type narrowing for properties.
    if (resolvesToProperty(qualifierType, attrName, context)) {
      return PyTypeUtil.derefOrUnknown(getTypeOfMember(qualifierType, null, attrName, refExpr, context, errors));
    }

    // This code performs a backwards traversal through the Control Flow Graph to analyze assignments.
    // It searches for WRITE instructions involving `qualifier.this_name` with the following behavior:
    //
    // 1. If WRITE instructions are found on all possible execution paths:
    //    - Returns a union type combining the types from all getType() calls on those instructions
    //
    // 2. If a WRITE instruction involving just the `qualifier` is found on any path
    //    (via PyTargetExpression or PyNamedParameter):
    //    - The analysis stops and returns null, ignoring any other paths
    //
    // 3. If a CallInstruction involving just the `qualifier` as an argument is found on any path:
    //    - We assume the call *might* have affeted the tupe of `this_name`, and return UnsafeUnion[result_from_cfg, result_from_targets]
    //
    // (see PyDefUseUtil.getLatestDefs)
    //
    // Note on getType() behavior for PyTargetExpression:
    // - First queries PyTypeProviders (including PyTypingTypeProvider)
    // - PyTypingTypeProvider checks if qualifier's class has a type annotation for 'this_name'
    //   and returns that annotated type if found
    // - If no providers return a type, falls back to returning the type of the assigned value

    final PyType finalQualifierType = qualifierType;
    return narrowQualifiedReferenceType(
      refExpr, context, () -> PyTypeUtil.derefOrUnknown(getTypeOfMember(finalQualifierType, null, attrName, refExpr, context, errors)));
  }

  /**
   * Returns the type of the qualified reference {@code refExpr} after the control flow narrows {@code declaredType}.
   * For example, {@code x.attr} has the type {@code str} after {@code if x.attr is not None:}, when its declared type is {@code str | None}.
   * A type provider that gives the declared type of an attribute in {@link PyTypeProvider#getReferenceExpressionType}
   * calls this function, because the control flow facts apply only when no type provider gives the type.
   *
   * @param declaredType gives the type of the attribute without the control flow facts
   */
  @ApiStatus.Internal
  public static @Nullable PyType narrowQualifiedReferenceType(@NotNull PyReferenceExpression refExpr,
                                                              @NotNull TypeEvalContext context,
                                                              @NotNull Supplier<? extends @Nullable PyType> declaredType) {
    final ControlFlowTypeResult controlFlowResult = getQualifiedReferenceTypeByControlFlow(refExpr, context);
    final PyType typeByControlFlow = controlFlowResult.type();
    if (!isUnknown(typeByControlFlow)) {
      if (controlFlowResult.foundPrefixCall()) {
        // A call with prefix as receiver/argument may or may not mutate it, so return UnsafeUnion of narrowed and declared types (PY-88265)
        PyType type = declaredType.get();
        if (isNoneType(type)) {
          type = PyAnyType.getUnknown();
        }
        return PyUnsafeUnionType.unsafeUnion(typeByControlFlow, type);
      }
      return typeByControlFlow;
    }

    return declaredType.get();
  }

  private static boolean resolvesToProperty(@Nullable PyType type,
                                            @NotNull String name,
                                            @NotNull TypeEvalContext context) {
    return switch (type) {
      case PyCompositeType compositeType ->
        ContainerUtil.exists(compositeType.getMembers(), member -> resolvesToProperty(member, name, context));
      case PyTypeVarType typeVarType ->
        typeVarType.getEffectiveBound() != null && resolvesToProperty(typeVarType.getEffectiveBound(), name, context);
      case PyClassType classType -> findProperty(classType, name, context) != null;
      case null, default -> false;
    };
  }

  private static @Nullable PyType getTypeFromTargets(@NotNull List<@NotNull PsiElement> targets,
                                                     @NotNull TypeEvalContext context,
                                                     @NotNull PyQualifiedExpression anchor) {
    final List<PyType> members = new ArrayList<>();
    final var overloadMembers = new ArrayList<>();
    for (PsiElement target : targets) {
      if (target == anchor) {
        continue;
      }

      if (overloadMembers.contains(target)) {
        continue;
      }

      if (!target.isValid()) {
        throw new PsiInvalidElementAccessException(anchor);
      }

      var member = getTypeFromTarget(target, context, anchor);
      if (Ref.deref(member) instanceof PyOverloadType && target instanceof PyFunction function) {
        overloadMembers.addAll(PyiUtil.getOverloads(function, context));
      }
      if (member != null) {
        members.add(member.get());
      }
    }

    return PyUnionType.unionOrUnknown(members);
  }

  private static @Nullable PyType getUnqualifiedReferenceTypeByControlFlow(@NotNull PyReferenceExpression refExpr,
                                                                           @NotNull TypeEvalContext context) {
    if (context.allowDataFlow(refExpr)) {
      final ScopeOwner scopeOwner = ScopeUtil.getScopeOwner(refExpr);
      final String name = refExpr.getReferencedName();
      if (name != null && scopeOwner != null) {
        final Scope scope = ControlFlowCache.getScope(scopeOwner);
        boolean useCfg = !scope.getNamedElements(name, false).isEmpty() && !scope.isGlobal(name) && !scope.isNonlocal(name) ||
                         ScopeUtil.getElementsOfAccessType(name, scopeOwner, ReadWriteInstruction.ACCESS.ASSERTTYPE).iterator().hasNext() ||
                         ScopeUtil.getElementsOfAccessType(name, scopeOwner, ReadWriteInstruction.ACCESS.READWRITE).iterator().hasNext();
        if (useCfg) {
          return getTypeByControlFlow(name, context, refExpr, scopeOwner).type();
        }
      }
    }
    return PyAnyType.getUnknown();
  }

  private static @NotNull ControlFlowTypeResult getQualifiedReferenceTypeByControlFlow(@NotNull PyReferenceExpression refExpr,
                                                                                       @NotNull TypeEvalContext context) {
    PyExpression qualifier = refExpr.getQualifier();
    if (context.allowDataFlow(refExpr) && qualifier != null) {
      PyExpression next = qualifier;
      while (next != null) {
        qualifier = next;
        next = qualifier instanceof PyQualifiedExpression ? ((PyQualifiedExpression)qualifier).getQualifier() : null;
      }
      final ScopeOwner scopeOwner = ScopeUtil.getScopeOwner(refExpr);
      final QualifiedName qname = refExpr.asQualifiedName();
      if (qname != null && scopeOwner != null) {
        return getTypeByControlFlow(qname.toString(), context, qualifier, scopeOwner);
      }
    }
    return new ControlFlowTypeResult(PyAnyType.getUnknown(), false);
  }

  private static @Nullable PropertyResolveResult findProperty(@NotNull PyClassType classType,
                                                              @NotNull String name,
                                                              @NotNull TypeEvalContext context) {
    // TODO PY-90645: This special-casing should be revisited and possibly removed once we handle data descriptors generically.
    // on a class object, a property defined on the metaclass is a data descriptor and takes
    // precedence over a member of the same name on the class itself. The class is an instance of its
    // metaclass, so the metaclass property's getter is invoked with the class object as the receiver.
    if (classType.isDefinition()
        && classType.getMetaClassType(context, true) instanceof PyClassType metaClassType) {
      final Property metaProperty = metaClassType.getPyClass().findProperty(name, true, context);
      if (metaProperty != null) {
        return new PropertyResolveResult(metaProperty, classType, true);
      }
    }
    final Property property = classType.getPyClass().findProperty(name, true, context);
    return property != null ? new PropertyResolveResult(property, classType, false) : null;
  }

  private record PropertyResolveResult(@NotNull Property property, @NotNull PyClassType selfType, boolean onMetaclass) {}

  /**
   * Returns the type of the attribute `attrName` of `type`.
   * The access goes through `type` itself, or through `selfType` when it is not `null`.
   *
   * @return a {@link Ref} that holds the attribute type, or `null` when `type` has no attribute `attrName`
   */
  private static @Nullable Ref<PyType> getTypeOfMember(@Nullable PyType type,
                                                       @Nullable PyInstantiableType<?> selfType,
                                                       @NotNull String attrName,
                                                       @NotNull PyQualifiedExpression anchor,
                                                       @NotNull TypeEvalContext context,
                                                       @Nullable List<ProblemMessage> errors) {
    if (type instanceof PyCompositeType compositeType) {
      List<@Nullable Ref<PyType>> members = ContainerUtil.map(
        compositeType.getMembers(), it -> getTypeOfMember(it, selfType, attrName, anchor, context, errors));
      if (compositeType instanceof PyIntersectionType) {
        List<@Nullable PyType> memberTypes = members.stream().filter(Objects::nonNull).map(Ref::get).toList();
        return memberTypes.isEmpty() ? null : Ref.create(PyIntersectionType.intersectionOrUnknown(memberTypes));
      }
      if (ContainerUtil.and(members, Objects::isNull)) return null;
      List<@Nullable PyType> memberTypes = ContainerUtil.map(members, PyTypeUtil::derefOrUnknown);
      return Ref.create(compositeType instanceof PyUnsafeUnionType
                        ? PyUnsafeUnionType.unsafeUnion(memberTypes)
                        : PyUnionType.unionOrUnknown(memberTypes));
    }

    // Return `str` for `__doc__` if a docstring is present; otherwise fall through to the regular `object.__doc__` attribute.
    if (PyNames.DOC.equals(attrName)) {
      PyDocStringOwner docStringOwner = switch (type) {
        case PyClassType classType -> classType.getPyClass();
        case PyModuleType moduleType -> moduleType.getModule();
        case PyCallableType callableType when callableType.getCallable() instanceof PyFunction function -> function;
        case null, default -> null;
      };
      if (docStringOwner != null && docStringOwner.getDocStringValue() != null) {
        return Ref.create(PyBuiltinCache.getInstance(docStringOwner).getStrType());
      }
    }

    if (type instanceof PyClassType classType) {
      return getTypeOfClassMember(classType, selfType == null ? classType : selfType, attrName, anchor, context, errors);
    }
    if (type instanceof PyTypeVarType typeVarType) {
      // Use type var bound/constraints for attribute resolution. Bind to type var itself.
      if (!typeVarType.getConstraints().isEmpty()) {
        List<@Nullable Ref<PyType>> types = ContainerUtil.map(typeVarType.getConstraints(),
                                                              it -> getTypeOfMember(it, typeVarType, attrName, anchor, context, errors));
        if (ContainerUtil.and(types, Objects::isNull)) return null;
        return Ref.create(PyUnionType.unionOrUnknown(ContainerUtil.map(types, PyTypeUtil::derefOrUnknown)));
      }
      else if (typeVarType.getBound() != null) {
        return getTypeOfMember(typeVarType.getBound(), typeVarType, attrName, anchor, context, errors);
      }
      return null;
    }
    // A qualifier of an unknown type declares no attribute. `Any` does declare every attribute, with the type `Any`.
    if (isUnknown(type)) {
      return null;
    }
    if (isAny(type)) {
      return Ref.create(PyAnyType.getAny());
    }
    // A function or a method has the attributes of its runtime class, such as `types.MethodType` for a bound method.
    // Its resolveMember takes the method reference as the location, which is the qualifier of `anchor`.
    final PyExpression qualifier = anchor.getQualifier();
    if ((type instanceof PyFunctionTypeImpl || type instanceof PyCallableTypeImpl) && qualifier != null &&
        !ContainerUtil.isEmpty(type.resolveMember(attrName, qualifier, AccessDirection.READ, PyResolveContext.defaultContext(context)))) {
      PyClassType runtimeClass = PyUtil.selectCallableTypeRuntimeClass((PyCallableType)type, qualifier, context);
      if (runtimeClass != null) {
        return getTypeOfClassMember(runtimeClass, runtimeClass, attrName, anchor, context, errors);
      }
    }
    var resolveResults = type.resolveMember(attrName, anchor, AccessDirection.READ, PyResolveContext.defaultContext(context));
    if (ContainerUtil.isEmpty(resolveResults)) {
      final Ref<PyType> getAttrType = PyCallExpressionHelper.getModuleGetAttrType(type, attrName, context);
      if (getAttrType != null) {
        return getAttrType;
      }
    }
    if (resolveResults != null) {
      List<PsiElement> resolvedElements = PyUtil.filterTopPriorityElements(resolveResults);
      return Ref.create(getTypeFromTargets(resolvedElements, context, anchor));
    }
    return null;
  }

  private static boolean bindsUnresolvedImport(@NotNull PyTargetExpression target) {
    String name = target.getName();
    return name != null && !target.isQualified() && PyUtil.isTopLevel(target) &&
           target.getContainingFile() instanceof PyFile module && bindsUnresolvedImport(module, name);
  }

  private static boolean bindsUnresolvedImport(@NotNull PyFile module, @NotNull String name) {
    return StreamEx.of(module.getImportTargets())
      .append(StreamEx.of(module.getFromImports()).flatArray(PyFromImportStatement::getImportElements))
      .anyMatch(element -> name.equals(element.getVisibleName()) && element.multiResolve().isEmpty());
  }

  private static @Nullable Ref<PyType> getTypeOfClassMember(@NotNull PyClassType classType,
                                                            @NotNull PyInstantiableType<?> selfType,
                                                            @NotNull String name,
                                                            @NotNull PyQualifiedExpression anchor,
                                                            @NotNull TypeEvalContext context,
                                                            @Nullable List<ProblemMessage> errors) {
    final PropertyResolveResult propertyResult = findProperty(classType, name, context);
    if (propertyResult != null) {
      if (!classType.isDefinition() || propertyResult.onMetaclass()) {
        return Ref.create(propertyResult.property().getType(propertyResult.selfType(), context));
      }
      return Ref.create(ObjectUtils.chooseNotNull(PyBuiltinCache.getInstance(anchor).getObjectType(PyNames.PROPERTY), PyAnyType.getUnknown()));
    }

    List<? extends RatedResolveResult> resolveResults =
      classType.resolveMember(name, null, AccessDirection.READ, PyResolveContext.noProperties(context));
    if (ContainerUtil.isEmpty(resolveResults)) {
      PyType nameArg = Optional.<PyType>ofNullable(PyLiteralType.stringLiteral(anchor, name)).orElse(PyAnyType.getUnknown());
      return PyCallExpressionHelper.getSpecialMethodCallType(classType, PyNames.GETATTR, List.of(new PyCallableArgument(nameArg)), context);
    }

    PyType memberType = PyTypeUtil.getTypeOfMember(resolveResults, context, anchor);
    PyInstantiableType<?> newClsType = selfType == classType && PyNames.NEW.equals(name)
                                       ? getNewClsArgumentType(classType, memberType, resolveResults, anchor, context)
                                       : null;
    PyType specializedMemberType =
      PyTypeUtil.specializeMemberType(classType, ObjectUtils.chooseNotNull(newClsType, selfType), memberType, context);

    boolean isFunction = specializedMemberType instanceof PyCallableType && !(specializedMemberType instanceof PyClassLikeType) ||
                         specializedMemberType instanceof PyOverloadType;
    if (isFunction) {
      // Callable that is also an instance attribute, as opposed to a normal method definition, as in:
      //
      // class C:
      //     attr: Callable[..., int]
      //
      // C().attr() # attr does not need binding its first parameter upon accessing it
      if (!selfType.isDefinition() && PyTypeUtil.isInstanceMember(resolveResults, context)) {
        return Ref.create(specializedMemberType);
      }
      PyClass memberOwner = PyTypeUtil.getContainingClass(resolveResults);
      return Ref.create(PyTypeUtil.bindFunction(selfType, specializedMemberType, memberOwner, context, errors));
    }

    final PyClassType noneType = PyBuiltinCache.getInstance(anchor).getNoneType();
    return Ref.create(noneType == null
                      ? specializedMemberType
                      : PyDescriptorTypeUtil.applyDescriptorGet(selfType, specializedMemberType, noneType, context));
  }

  /**
   * `__new__` is an implicit static method, so in a call `C.__new__(cls)` or `super().__new__(cls)` its `Self` comes from the `cls`
   * argument.
   * Returns the type of that argument when it is a class object or a `type[T]` that is assignable to `C`, otherwise `null`.
   * With `null`, `Self` stays `C`, and a wrong argument is reported against `type[C]`.
   * A member type without generics also gives `null`, because `Self` cannot change it.
   */
  private static @Nullable PyInstantiableType<?> getNewClsArgumentType(@NotNull PyClassType classType,
                                                                      @Nullable PyType memberType,
                                                                      @NotNull List<? extends RatedResolveResult> resolveResults,
                                                                      @NotNull PyQualifiedExpression anchor,
                                                                      @NotNull TypeEvalContext context) {
    if (!(classType.isDefinition() || isSuperCallQualifier(anchor)) ||
        !(anchor.getParent() instanceof PyCallExpression call) || call.getCallee() != anchor) {
      return null;
    }
    if (!PyTypeChecker.hasGenerics(memberType, context) ||
        !ContainerUtil.and(resolveResults, result -> PyUtil.isNewMethod(result.getElement()))) {
      return null;
    }
    PyExpression[] arguments = call.getArguments();
    if (arguments.length == 0 || arguments[0] instanceof PyKeywordArgument || arguments[0] instanceof PyStarArgument) {
      return null;
    }
    // The type of an unannotated parameter can come from its usages.
    // This call is one of them, so the evaluation would enter this callee again.
    if (arguments[0] instanceof PyReferenceExpression reference && !reference.isQualified() &&
        reference.getReference(PyResolveContext.defaultContext(context)).resolve() instanceof PyNamedParameter parameter &&
        !parameter.isSelf() && parameter.getAnnotationValue() == null && parameter.getTypeCommentAnnotation() == null) {
      return null;
    }
    if (context.getType(arguments[0]) instanceof PyInstantiableType<?> clsType &&
        (clsType instanceof PyClassType || clsType instanceof PyTypeVarType) &&
        clsType.isDefinition() &&
        PyTypeChecker.match(classType.toInstance(), clsType.toInstance(), context)) {
      return clsType;
    }
    return null;
  }

  private static boolean isSuperCallQualifier(@NotNull PyQualifiedExpression anchor) {
    return anchor.getQualifier() instanceof PyCallExpression qualifier && PyUtil.isSuperCall(qualifier);
  }

  private static @Nullable Ref<PyType> getTypeFromTarget(@NotNull PsiElement target,
                                                         @NotNull TypeEvalContext context,
                                                         @NotNull PyQualifiedExpression anchor) {
    if (!(target instanceof PyTargetExpression)) {  // PyTargetExpression will ask about its type itself
      final Ref<PyType> pyType = getReferenceTypeFromProviders(target, context, anchor);
      if (pyType != null) {
        return pyType;
      }
    }
    if (target instanceof PyFunction function) {
      final PyDecoratorList decoratorList = function.getDecoratorList();
      if (decoratorList != null) {
        final PyDecorator propertyDecorator = decoratorList.findDecorator(PyNames.PROPERTY);
        if (propertyDecorator != null) {
          return Ref.create(ObjectUtils.chooseNotNull(PyBuiltinCache.getInstance(target).getObjectType(PyNames.PROPERTY), PyAnyType.getUnknown()));
        }
        for (PyDecorator decorator : decoratorList.getDecorators()) {
          final QualifiedName qName = decorator.getQualifiedName();
          if (qName != null && (qName.endsWith(PyNames.SETTER) || qName.endsWith(PyNames.DELETER) || qName.endsWith(PyNames.GETTER))) {
            return Ref.create(ObjectUtils.chooseNotNull(PyBuiltinCache.getInstance(target).getObjectType(PyNames.PROPERTY), PyAnyType.getUnknown()));
          }
        }
      }
      final List<PyCallableType> items = StreamEx.of(PyiUtil.getOverloads(function, context))
        .map(overload -> context.getType(overload))
        .select(PyCallableType.class)
        .toList();
      if (!items.isEmpty()) {
        return Ref.create(new PyOverloadType(items, PyiUtil.isOverload(function, context) ? null : Ref.create(context.getType(function))));
      }
    }
    if (target instanceof PyTypedElement) {
      PyType type = context.getType((PyTypedElement)target);
      // Widen literal types for non-Final instance attributes in cross-method access.
      // Same-function flow-sensitive access takes an early return via getQualifiedReferenceTypeByControlFlow
      // and never reaches this code, so widening here only applies to cross-scope resolution.
      if (anchor.isQualified() && target instanceof PyTargetExpression targetExpr && targetExpr.isQualified()) {
        type = PyTypeUtil.upcastAttributeLiteral(targetExpr, type, context);
      }
      // `x = None` after `except ImportError` is `Unknown | None` in the module itself; a known object only shares the name
      if (isNoneType(type) && target instanceof PyTargetExpression targetExpr && bindsUnresolvedImport(targetExpr)) {
        type = PyUnionType.unionOrUnknown(type, PyAnyType.getUnknown());
      }
      return Ref.create(type);
    }
    if (target instanceof PsiDirectory dir) {
      final PsiFile file = dir.findFile(PyNames.INIT_DOT_PY);
      if (file instanceof PyFile pyFile) {
        return Ref.create(context.getType(pyFile));
      }
      if (PyUtil.isPackage(dir, anchor)) {
        final PsiFile containingFile = anchor.getContainingFile();
        if (containingFile instanceof PyFile) {
          final QualifiedName qualifiedName = QualifiedNameFinder.findShortestImportableQName(dir);
          if (qualifiedName != null) {
            final PyImportedModule module = new PyImportedModule(null, (PyFile)containingFile, qualifiedName);
            return Ref.create(new PyImportedModuleType(module));
          }
        }
      }
    }
    return null;
  }

  /**
   * Returns the type that the module-level {@code __getattr__} of the source module gives to an unresolved name of
   * {@code from module import name}. The resolve results of such a name have no element, only the import element as the definer.
   */
  private static @Nullable Ref<PyType> getTypeOfUnresolvedImport(@NotNull List<ResolveResult> resolveResults,
                                                                 @NotNull TypeEvalContext context) {
    for (ResolveResult result : resolveResults) {
      if (result instanceof ImportedResolveResult importedResult &&
          importedResult.getElement() == null &&
          importedResult.getDefiner() instanceof PyImportElement importElement &&
          importElement.getContainingImportStatement() instanceof PyFromImportStatement fromImport) {
        final QualifiedName importedQName = importElement.getImportedQName();
        if (importedQName == null) continue;
        for (PsiElement source : fromImport.resolveImportSourceCandidates()) {
          if (PyUtil.turnDirIntoInit(source) instanceof PyFile module) {
            String lastComponent = importedQName.getLastComponent();
            if (lastComponent == null) {
              return Ref.create(PyAnyType.getUnknown());
            }
            final Ref<PyType> getAttrType = PyCallExpressionHelper.getModuleGetAttrType(module, lastComponent, context);
            if (getAttrType != null) {
              return getAttrType;
            }
          }
        }
      }
    }
    return null;
  }

  private static @NotNull ControlFlowTypeResult getTypeByControlFlow(@NotNull String name,
                                                                      @NotNull TypeEvalContext context,
                                                                      @NotNull PyExpression anchor,
                                                                      @NotNull ScopeOwner scopeOwner) {
    if (!Registry.is("python.use.better.control.flow.type.inference")) {
      return getTypeByControlFlowOld(name, context, anchor, scopeOwner);
    }

    final PyAugAssignmentStatement augAssignment = PsiTreeUtil.getParentOfType(anchor, PyAugAssignmentStatement.class);
    final PyElement element = augAssignment != null ? augAssignment : anchor;

    final Instruction[] flow = ControlFlowCache.getControlFlow(scopeOwner).getInstructions();
    final int thisInstructionIdx = ControlFlowUtil.findInstructionNumberByElement(flow, element);
    if (thisInstructionIdx == -1) return new ControlFlowTypeResult(PyAnyType.getUnknown(), false);
    final Instruction thisInstruction = flow[thisInstructionIdx];

    final PyDefUseUtil.LatestDefsResult defsResult = PyDefUseUtil.getLatestDefs(scopeOwner, name, element, true, false, context);
    final List<Instruction> defs = defsResult.defs();

    // Pre-warm the types of earlier definitions so the recursive evaluation below stays shallow (PY-89956).
    warmEarlierDefinitionTypes(context, anchor, flow, name, thisInstruction.num());

    // If earlier definitions were not found, variable may be unbound. Choose Unknown as type.
    PyType deducedType = StreamEx.of(defs)
      .filter(def -> def.num() < thisInstruction.num())
      .map(def -> getTypeFromInstruction(context, anchor, def))
      .nonNull()
      .map(r -> Objects.requireNonNull(r).get())
      .collect(PyTypeUtil.toUnion());

    final boolean foundPrefixCall = defsResult.foundPrefixCall();
    final var laterDefs = StreamEx.of(defs).filter(def -> def.num() > thisInstruction.num()).toList();
    if (laterDefs.isEmpty()) {
      return new ControlFlowTypeResult(deducedType, foundPrefixCall);
    }

    for (int i = 0; i < CYCLE_FIXED_POINT_ANALYSIS_ITERATION_THRESHOLD; i++) {
      final var t = deducedType;
      final @Nullable Ref<PyType> typeOfLaterDefinitions = context.assumeType(anchor, deducedType, ctx -> {
        var types = new ArrayList<PyType>();
        for (var def : laterDefs) {
          PyType type = null;
          if (t != null && ctx instanceof TypeEvalContextImpl.AssumptionContext assumptionCtx) {
            type = assumptionCtx.getKnownTypeForInstruction(anchor, t, def.num());
          }
          if (type == null) {
            @Nullable Ref<PyType> typeRef = getTypeFromInstruction(ctx, anchor, def);
            if (typeRef != null) {
              PyType typeFromInstruction = typeRef.get();
              if (t != null && typeFromInstruction != null && ctx instanceof TypeEvalContextImpl.AssumptionContext assumptionCtx) {
                assumptionCtx.setKnownTypeForInstruction(anchor, t, def.num(), typeFromInstruction);
              }
              types.add(typeFromInstruction);
            }
          }
          else {
            types.add(type);
          }
        }
        return types.isEmpty() ? null : Ref.create(PyUnionType.unionOrUnknown(types));
      });

      if (typeOfLaterDefinitions == null) {
        return new ControlFlowTypeResult(deducedType, foundPrefixCall);
      }
      PyType newType = PyUnionType.unionOrUnknown(deducedType, typeOfLaterDefinitions.get());
      if (Objects.equals(deducedType, newType)) {
        return new ControlFlowTypeResult(deducedType, foundPrefixCall);
      }
      deducedType = newType;
    }

    // No fixed point: an operation such as `x = -~x` makes a new literal on each iteration.
    return new ControlFlowTypeResult(PyLiteralType.upcastLiteralToClass(deducedType), foundPrefixCall);
  }

  /**
   * Pre-computes, in ascending control-flow order, the types of all earlier definitions of {@code name}
   * in the scope, so they are memoized in {@code context} before the recursive def-use evaluation in
   * {@link #getTypeByControlFlow} needs them.
   * <p>
   * Without this, a long linear chain of definitions where each depends on the previous one (e.g. repeated
   * {@code x = x}) is walked one definition per stack frame and overflows the stack (PY-89956): the
   * per-element {@link com.intellij.openapi.util.RecursionManager} key differs on every lap, and the lazy
   * type cache only fills on unwind -- after the descent has already reached full depth. Evaluating
   * earliest-first makes every later step hit the cache, which bounds the recursion depth. This only
   * reorders evaluation; it never changes the computed types, and short chains are left untouched.
   */
  private static void warmEarlierDefinitionTypes(@NotNull TypeEvalContext context,
                                                 @NotNull PyExpression anchor,
                                                 Instruction @NotNull [] flow,
                                                 @NotNull String name,
                                                 int thisInstructionNum) {
    if (Boolean.TRUE.equals(ourWarmingDefUseChain.get())) return;
    final List<ReadWriteInstruction> earlierWrites = StreamEx.of(flow)
      .select(ReadWriteInstruction.class)
      .filter(rw -> rw.num() < thisInstructionNum && rw.getAccess().isWriteAccess() && name.equals(rw.getName()))
      .toList();
    if (earlierWrites.size() < WARM_DEF_USE_THRESHOLD) return;
    ourWarmingDefUseChain.set(Boolean.TRUE);
    try {
      for (ReadWriteInstruction def : earlierWrites) {
        ProgressManager.checkCanceled();
        getTypeFromInstruction(context, anchor, def);
      }
    }
    finally {
      ourWarmingDefUseChain.set(Boolean.FALSE);
    }
  }

  private static @Nullable Ref<PyType> getTypeFromInstruction(@NotNull TypeEvalContext context,
                                                              @NotNull PyExpression anchor,
                                                              @NotNull Instruction instr) {
    if (instr instanceof ReadWriteInstruction readWriteInstruction) {
      return readWriteInstruction.getType(context, anchor);
    }
    if (instr instanceof ConditionalInstruction conditionalInstruction) {
      final PyType conditionType = context.getType((PyTypedElement)conditionalInstruction.getCondition());
      if (conditionType instanceof PyNarrowedType narrowedType && narrowedType.isBound()) {
        var arguments = narrowedType.getOriginal().getArguments();
        if (!ArrayUtil.isEmpty(arguments)) {
          var firstArgument = arguments[0];
          PyType type = narrowedType.getNarrowedType();
          if (firstArgument instanceof PyReferenceExpression && type != null) {
            @Nullable PyType initial = context.getType(firstArgument);
            boolean positive = conditionalInstruction.getResult() ^ narrowedType.getNegated();
            if (narrowedType.getTypeIs()) {
              return PyTypeAssertionEvaluator.createAssertionType(initial, type, positive, true, context);
            }
            return Ref.create((positive) ? type : initial);
          }
        }
      }
    }
    return null;
  }

  private static @NotNull ControlFlowTypeResult getTypeByControlFlowOld(@NotNull String name,
                                                                         @NotNull TypeEvalContext context,
                                                                         @NotNull PyExpression anchor,
                                                                         @NotNull ScopeOwner scopeOwner) {
    final PyAugAssignmentStatement augAssignment = PsiTreeUtil.getParentOfType(anchor, PyAugAssignmentStatement.class);
    final PyElement element = augAssignment != null ? augAssignment : anchor;
    final PyDefUseUtil.LatestDefsResult defsResult = PyDefUseUtil.getLatestDefs(scopeOwner, name, element, true, false, context);
    final List<Instruction> defs = defsResult.defs();
    final PyType combinedType = StreamEx.of(defs)
      .map(instr -> {
        if (instr.getElement() == anchor) {
          // exclude recursive definition (example: type of 'i++' inside a loop)
          return null;
        }
        if (instr instanceof ReadWriteInstruction readWriteInstruction) {
          return readWriteInstruction.getType(context, anchor);
        }
        if (instr instanceof ConditionalInstruction conditionalInstruction) {
          if (context.getType((PyTypedElement)conditionalInstruction.getCondition()) instanceof PyNarrowedType narrowedType
              && narrowedType.isBound()) {
            var arguments = narrowedType.getOriginal().getArguments();
            if (!ArrayUtil.isEmpty(arguments)) {
              var firstArgument = arguments[0];
              PyType type = narrowedType.getNarrowedType();
              if (firstArgument instanceof PyReferenceExpression && type != null) {
                @Nullable PyType initial = context.getType(firstArgument);
                boolean positive = conditionalInstruction.getResult() ^ narrowedType.getNegated();
                if (narrowedType.getTypeIs()) {
                  return PyTypeAssertionEvaluator.createAssertionType(initial, type, positive, false, context);
                }
                return Ref.create(positive ? type : initial);
              }
            }
          }
        }
        return null;
      })
      .nonNull()
      .map(r -> Objects.requireNonNull(r).get())
      .collect(PyTypeUtil.toUnion());
    return new ControlFlowTypeResult(combinedType, defsResult.foundPrefixCall());
  }

  public static @Nullable Ref<PyType> getReferenceTypeFromProviders(@NotNull PsiElement target,
                                                                    @NotNull TypeEvalContext context,
                                                                    @Nullable PsiElement anchor) {
    return PyTypeProvider.EP_NAME.computeSafeIfAny(provider -> provider.getReferenceType(target, context, anchor));
  }

  @Override
  public void subtreeChanged() {
    super.subtreeChanged();
    myQualifiedName = null;
  }

  private static final class MultiFollowQueueNode {

    private final @NotNull PyReferenceExpression myReferenceExpression;

    private final @NotNull List<PyExpression> myQualifiers;

    private MultiFollowQueueNode(@NotNull PyReferenceExpression referenceExpression, @NotNull List<PyExpression> qualifiers) {
      myReferenceExpression = referenceExpression;
      myQualifiers = qualifiers;
    }

    public static @NotNull MultiFollowQueueNode create(@Nullable MultiFollowQueueNode previous,
                                                       @NotNull PyReferenceExpression referenceExpression) {
      final PyExpression qualifier = referenceExpression.getQualifier();
      final List<PyExpression> previousQualifiers = previous == null ? Collections.emptyList() : previous.myQualifiers;
      final List<PyExpression> newQualifiers = qualifier == null ? previousQualifiers : ContainerUtil.append(previousQualifiers, qualifier);

      return new MultiFollowQueueNode(referenceExpression, newQualifiers);
    }
  }
}
