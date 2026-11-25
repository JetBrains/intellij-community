// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.codeInsight.stdlib;

import com.google.common.collect.Streams;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.ProtectionLevel;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.psi.AccessDirection;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyBinaryExpression;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyCallExpression.PyArgumentsMapping;
import com.jetbrains.python.psi.PyCallSiteExpression;
import com.jetbrains.python.psi.PyCallable;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecoratable;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyKnownDecorator;
import com.jetbrains.python.psi.PyKnownDecoratorUtil;
import com.jetbrains.python.psi.PyNumericLiteralExpression;
import com.jetbrains.python.psi.PyQualifiedNameOwner;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PySequenceExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.impl.PyCallExpressionHelper;
import com.jetbrains.python.psi.impl.PyEvaluator;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.psi.impl.PyReferenceExpressionImpl;
import com.jetbrains.python.psi.impl.PyTargetExpressionImpl;
import com.jetbrains.python.psi.impl.PyTypeProvider;
import com.jetbrains.python.psi.impl.stubs.PyEnumAttributeStubType;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.PyResolveUtil;
import com.jetbrains.python.psi.stubs.PyEnumAttributeStub;
import com.jetbrains.python.psi.stubs.PyLiteralKind;
import com.jetbrains.python.psi.stubs.PyTargetExpressionStub;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyCallableParameter;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.PyCallableTypeImpl;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyCollectionTypeImpl;
import com.jetbrains.python.psi.types.PyEnumMemberDeclarationProvider;
import com.jetbrains.python.psi.types.PyLiteralType;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.PyTypeProviderBase;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.jetbrains.python.PyNames.isDunder;
import static com.jetbrains.python.PyNames.isSunder;
import static com.jetbrains.python.psi.PyUtil.as;


public final class PyStdlibTypeProvider extends PyTypeProviderBase {

  public static @Nullable PyStdlibTypeProvider getInstance() {
    for (PyTypeProvider typeProvider : EP_NAME.getExtensionList()) {
      if (typeProvider instanceof PyStdlibTypeProvider) {
        return (PyStdlibTypeProvider)typeProvider;
      }
    }
    return null;
  }

  @Override
  public Ref<PyType> getReferenceType(@NotNull PsiElement referenceTarget, @NotNull TypeEvalContext context, @Nullable PsiElement anchor) {
    PyType type = getBaseStringType(referenceTarget);
    if (type != null) {
      return Ref.create(type);
    }
    Ref<PyType> enumType = getEnumType(referenceTarget, context, anchor);
    if (enumType != null) {
      return enumType;
    }
    return null;
  }

  @Override
  public @Nullable PyType getCallableType(@NotNull PyCallable callable, @NotNull TypeEvalContext context) {
    return Ref.deref(getTransformedEnumAttributeType(callable, context));
  }

  @Override
  public @Nullable PyType getReferenceExpressionType(@NotNull PyReferenceExpression referenceExpression, @NotNull TypeEvalContext context) {
    if (!referenceExpression.isQualified()) {
      final String name = referenceExpression.getReferencedName();
      if (PyNames.NONE.equals(name)) {
        return PyBuiltinCache.getInstance(referenceExpression).getNoneType();
      }
      else if (PyNames.FALSE.equals(name) || PyNames.TRUE.equals(name)) {
        return PyBuiltinCache.getInstance(referenceExpression).getBoolType();
      }
      return getEnumMemberValueTypeInClassBody(referenceExpression, context);
    }
    PyType boundMethodSelfType = getBoundMethodSelfType(referenceExpression, context);
    if (boundMethodSelfType != null) {
      return PyReferenceExpressionImpl.narrowQualifiedReferenceType(referenceExpression, context, () -> boundMethodSelfType);
    }
    return getEnumValueTypeOfStubOverride(referenceExpression, context);
  }

  /**
   * The {@code __self__} of a bound method is the object that the method is bound to: the instance of a method,
   * the class of a class method.
   */
  private static @Nullable PyType getBoundMethodSelfType(@NotNull PyReferenceExpression referenceExpression,
                                                         @NotNull TypeEvalContext context) {
    if (!DUNDER_SELF.equals(referenceExpression.getReferencedName())) return null;
    if (!(referenceExpression.getQualifier() instanceof PyReferenceExpression methodReference)) return null;
    if (!(context.getType(methodReference) instanceof PyCallableType callableType)) return null;
    PyExpression receiver = PyUtil.getBoundMethodReceiver(callableType, methodReference, context);
    if (receiver == null) return null;
    PyType receiverType = context.getType(receiver);
    if (!(callableType.getCallable() instanceof PyFunction function) || function.getModifier() != PyFunction.Modifier.CLASSMETHOD) {
      return receiverType;
    }
    return PyTypeUtil.toStream(receiverType)
      .map(type -> type instanceof PyClassType classType && !classType.isDefinition() ? classType.toClass() : type)
      .collect(PyTypeUtil.toUnion(receiverType));
  }

  /**
   * In the body of an enum class, the name of a member refers to its assigned value, as in {@code B = A + 1}.
   * The metaclass turns the values into members only after the class body is executed.
   */
  private static @Nullable PyType getEnumMemberValueTypeInClassBody(@NotNull PyReferenceExpression referenceExpression,
                                                                    @NotNull TypeEvalContext context) {
    if (!(ScopeUtil.getScopeOwner(referenceExpression) instanceof PyClass cls)) return null;
    // A base class is not in the statement list, so the metaclass below cannot lead back to this method through a base
    if (!PsiTreeUtil.isAncestor(cls.getStatementList(), referenceExpression, true)) return null;
    // A value can name its own attribute, as in `A = A + 1`, and `__metaclass__` can name an attribute of the class
    return RecursionManager.doPreventingRecursion(referenceExpression, false, () -> {
      // Resolve first, so that a name from an outer scope, as in `__metaclass__ = Meta`, never needs the metaclass
      if (!(resolveInEnumClassBody(referenceExpression, cls, context) instanceof PyTargetExpression target)) return null;
      if (!isCustomEnum(cls, context)) return null;
      EnumAttributeInfo info = getEnumAttributeInfo(cls, target, context);
      if (info == null || info.attributeKind != EnumAttributeKind.MEMBER) return null;
      return info.assignedValueType != null ? info.assignedValueType : PyAnyType.getUnknown();
    });
  }

  /**
   * Returns the attribute of {@code enumClass} that the unqualified {@code referenceExpression} in its body refers to.
   */
  private static @Nullable PsiElement resolveInEnumClassBody(@NotNull PyReferenceExpression referenceExpression,
                                                             @NotNull PyClass enumClass,
                                                             @NotNull TypeEvalContext context) {
    if (referenceExpression.isQualified()) return null;
    List<PsiElement> resolved = PyUtil.multiResolveTopPriority(referenceExpression, PyResolveContext.defaultContext(context));
    PsiElement element = ContainerUtil.getOnlyItem(resolved);
    return element != null && ScopeUtil.getScopeOwner(element) == enumClass ? element : null;
  }

  private static @Nullable PyType getBaseStringType(@NotNull PsiElement referenceTarget) {
    final PyBuiltinCache builtinCache = PyBuiltinCache.getInstance(referenceTarget);
    if (referenceTarget instanceof PyElement && builtinCache.isBuiltin(referenceTarget) &&
        PyNames.BASESTRING.equals(((PyElement)referenceTarget).getName())) {
      return builtinCache.getStrOrUnicodeType(true);
    }
    return null;
  }

  /**
   * If {@code element} is an enum member returns it's {@link PyLiteralType}, otherwise {@code null}.
   */
  @ApiStatus.Internal
  public static @Nullable PyLiteralType getEnumMemberType(@NotNull PsiElement element, @NotNull TypeEvalContext context) {
    return ObjectUtils.tryCast(Ref.deref(getTransformedEnumAttributeType(element, context)), PyLiteralType.class);
  }

  private static @Nullable Ref<PyType> getEnumType(@NotNull PsiElement referenceTarget, @NotNull TypeEvalContext context,
                                                   @Nullable PsiElement anchor) {
    @Nullable Ref<PyType> enumAttributeType = getTransformedEnumAttributeType(referenceTarget, context);
    if (enumAttributeType != null) {
      return enumAttributeType;
    }
    if (referenceTarget instanceof PyQualifiedNameOwner qualifiedNameOwner) {
      final String name = qualifiedNameOwner.getQualifiedName();
      if ((PyNames.TYPE_ENUM + ".name").equals(name)) {
        var nameType = getEnumNameType(referenceTarget, context, anchor);
        return Ref.create(nameType != null ? nameType : ObjectUtils.chooseNotNull(PyBuiltinCache.getInstance(referenceTarget).getStrType(), PyAnyType.getUnknown()));
      }
      else if ((PyNames.TYPE_ENUM_FLAG + ".name").equals(name)) {
        var nameType = getEnumNameType(referenceTarget, context, anchor);
        if (nameType != null) {
          return Ref.create(nameType);
        }
        var builtinCache = PyBuiltinCache.getInstance(referenceTarget);
        return Ref.create(PyUnionType.unionOrUnknown(ObjectUtils.chooseNotNull(builtinCache.getStrType(), PyAnyType.getUnknown()),
                                                     ObjectUtils.chooseNotNull(builtinCache.getNoneType(), PyAnyType.getUnknown())));
      }
      else if ("enum.IntEnum.value".equals(name) && anchor instanceof PyReferenceExpression) {
        PyType memberValueType = getEnumValueTypeFromQualifier(anchor, context);
        return Ref.create(memberValueType != null ? memberValueType : ObjectUtils.chooseNotNull(PyBuiltinCache.getInstance(referenceTarget).getIntType(), PyAnyType.getUnknown()));
      }
      else if ("enum.StrEnum.value".equals(name) && anchor instanceof PyReferenceExpression) {
        PyType memberValueType = getEnumValueTypeFromQualifier(anchor, context);
        return Ref.create(memberValueType != null ? memberValueType : ObjectUtils.chooseNotNull(PyBuiltinCache.getInstance(referenceTarget).getStrType(), PyAnyType.getUnknown()));
      }
      else if ((PyNames.TYPE_ENUM_FLAG + ".value").equals(name) && anchor instanceof PyReferenceExpression) {
        PyType memberValueType = getEnumValueTypeFromQualifier(anchor, context);
        return Ref.create(memberValueType != null ? memberValueType : ObjectUtils.chooseNotNull(PyBuiltinCache.getInstance(referenceTarget).getIntType(), PyAnyType.getUnknown()));
      }
      else if ((PyNames.TYPE_ENUM + ".value").equals(name) && anchor instanceof PyReferenceExpression) {
        // An enum value is retrieved programmatically, e.g. MyEnum[name].value, or just type-hinted
        PyType memberValueType = getEnumValueTypeFromQualifier(anchor, context);
        if (memberValueType != null) {
          return Ref.create(memberValueType);
        }
      }
      else if ("enum.EnumMeta.__members__".equals(name)) {
        Ref<PyType> membersType = getEnumMembersMappingType(referenceTarget, anchor, context);
        if (membersType != null) {
          return membersType;
        }
      }
    }
    @Nullable PyType enumAutoType = getEnumAutoConstructorType(referenceTarget, context, anchor);
    if (enumAutoType != null) {
      return Ref.create(enumAutoType);
    }
    return null;
  }

  /**
   * The value type of the enum member (or enum instance) that qualifies a {@code .value} access at {@code anchor}, or
   * {@code null} when the AST is unavailable or the qualifier is not a custom enum. If the qualifier is a specific
   * member (e.g. {@code MyEnum.B}), its own value type is used; otherwise the union of all members' value types.
   */
  private static @Nullable PyType getEnumValueTypeFromQualifier(@Nullable PsiElement anchor, @NotNull TypeEvalContext context) {
    if (!(anchor instanceof PyReferenceExpression anchorExpr) || !context.maySwitchToAST(anchor)) return null;
    final PyExpression qualifier = anchorExpr.getQualifier();
    if (qualifier == null) return null;
    PyClassType enumType = as(context.getType(qualifier), PyClassType.class);
    if (enumType == null || !isCustomEnum(enumType.getPyClass(), context)) return null;
    String memberName = enumType instanceof PyLiteralType literalType ? literalType.getEnumMemberName() : null;
    return getEnumMemberValueType(enumType.getPyClass(), memberName, context);
  }

  private static final String DUNDER_SELF = "__self__";
  private static final Set<String> ENUM_PROPERTY_DECORATORS = Set.of("enum.property", "types.DynamicClassAttribute");

  /**
   * The value type of the enum member that qualifies {@code referenceExpression}, when the expression accesses {@code value}
   * and {@code value} resolves to an override in a stub. The stub declares the override as an enum property.
   * The qualifier is a member or an instance of the enum, not the enum class.
   * The member value type is used only when it is known and matches the declared return type of the override.
   * Otherwise, returns {@code null}.
   * The overrides in the {@code enum} module are out of scope, because {@link #getEnumType} gives their types.
   */
  private static @Nullable PyType getEnumValueTypeOfStubOverride(@NotNull PyReferenceExpression referenceExpression,
                                                                 @NotNull TypeEvalContext context) {
    if (!"value".equals(referenceExpression.getReferencedName()) || AccessDirection.of(referenceExpression) != AccessDirection.READ) {
      return null;
    }
    List<PsiElement> resolved = PyUtil.multiResolveTopPriority(referenceExpression, PyResolveContext.defaultContext(context));
    if (!(ContainerUtil.getOnlyItem(resolved) instanceof PyFunction function) ||
        !(function.getContainingFile() instanceof PyiFile stubFile)) {
      return null;
    }
    PyClass cls = function.getContainingClass();
    if (cls == null || !isCustomEnum(cls, context) || isInEnumModule(cls) || !isEnumProperty(function, stubFile, context)) return null;
    PyType memberValueType = getEnumValueTypeFromQualifier(referenceExpression, context);
    if (memberValueType == null || hasAnyOrUnknownMember(memberValueType)) return null;
    if (context.getType(Objects.requireNonNull(referenceExpression.getQualifier())) instanceof PyClassType qualifierType &&
        qualifierType.isDefinition()) {
      return null;
    }
    return PyTypeChecker.match(context.getReturnType(function), memberValueType, context) ? memberValueType : null;
  }

  private static boolean hasAnyOrUnknownMember(@NotNull PyType type) {
    Collection<PyType> members = type instanceof PyUnionType unionType ? unionType.getMembers() : List.of(type);
    return ContainerUtil.exists(members, member -> member == null || member instanceof PyAnyType);
  }

  private static boolean isInEnumModule(@NotNull PyClass cls) {
    String qualifiedName = cls.getQualifiedName();
    return qualifiedName != null && qualifiedName.startsWith("enum.");
  }

  private static boolean isEnumProperty(@NotNull PyFunction function, @NotNull PyiFile stubFile, @NotNull TypeEvalContext context) {
    PyDecoratorList decoratorList = function.getDecoratorList();
    if (decoratorList == null) return false;
    for (PyDecorator decorator : decoratorList.getDecorators()) {
      QualifiedName qualifiedName = decorator.getQualifiedName();
      if (qualifiedName == null) continue;
      // The imports name the decorator also where it does not resolve, as `enum.property` before Python 3.11
      List<QualifiedName> importedNames = PyKnownDecoratorUtil.importedQualifiedNames(qualifiedName, stubFile);
      if (importedNames != null && ContainerUtil.exists(importedNames, name -> ENUM_PROPERTY_DECORATORS.contains(name.toString()))) {
        return true;
      }
      for (PsiElement resolved : PyResolveUtil.resolveQualifiedNameInScope(qualifiedName, stubFile, context)) {
        if (resolved instanceof PyQualifiedNameOwner owner && ENUM_PROPERTY_DECORATORS.contains(owner.getQualifiedName())) {
          return true;
        }
      }
    }
    return false;
  }

  // Returns the type of enum attribute value transformed by 'EnumType' metaclass or null, if the attribute value is not transformed
  private static @Nullable Ref<PyType> getTransformedEnumAttributeType(@NotNull PsiElement element, @NotNull TypeEvalContext context) {
    return RecursionManager.doPreventingRecursion(element, false, () -> getTransformedEnumAttributeTypeImpl(element, context));
  }

  private static @Nullable Ref<PyType> getTransformedEnumAttributeTypeImpl(@NotNull PsiElement element, @NotNull TypeEvalContext context) {
    if (!(element instanceof PyTargetExpression) && !(element instanceof PyDecoratable)) return null;
    if (!(ScopeUtil.getScopeOwner(element) instanceof PyClass cls && isCustomEnum(cls, context))) return null;

    if (element instanceof PyTargetExpression targetExpression) {
      EnumAttributeInfo info = getEnumAttributeInfo(cls, targetExpression, context);
      if (info != null) {
        PyType type;
        if (info.attributeKind == EnumAttributeKind.MEMBER) {
          type = PyLiteralType.enumMember(cls, Objects.requireNonNull(targetExpression.getName()));
        }
        else {
          type = info.assignedValueType;
        }
        return Ref.create(type);
      }
    }
    else if (isEnumMember((PyDecoratable)element, context)) {
      if (element instanceof PyQualifiedNameOwner qualifiedNameOwner) {
        String name = qualifiedNameOwner.getName();
        if (name != null) {
          return Ref.create(PyLiteralType.enumMember(cls, name));
        }
      }
    }
    return null;
  }

  @ApiStatus.Internal
  public static boolean isCustomEnum(@NotNull PyClass cls, @NotNull TypeEvalContext context) {
    return isEnum(cls, context) && !PyNames.TYPE_ENUM.equals(cls.getQualifiedName());
  }

  @ApiStatus.Internal
  public static boolean isEnum(@NotNull PyClass cls, @NotNull TypeEvalContext context) {
    return cls.getMetaClassType(true, context) instanceof PyClassType metaClassType &&
           metaClassType.getPyClass().isSubclass(PyNames.TYPE_ENUM_META, context);
  }

  /**
   * Returns true if and only if {@code cls} is an enum class with one member or more.
   * Such a class accepts no subclass.
   */
  @ApiStatus.Internal
  public static boolean isFinalEnum(@NotNull PyClass cls, @NotNull TypeEvalContext context) {
    // The stream can hold a null for a member without a name, so do not use findAny()
    return isCustomEnum(cls, context) && getEnumMembers(cls, context).iterator().hasNext();
  }

  @ApiStatus.Internal
  public static Stream<PyLiteralType> getEnumMembers(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    assert isCustomEnum(enumClass, context);

    return Streams
      .concat(
        enumClass.getClassAttributes().stream().filter(targetExpr -> {
          EnumAttributeInfo info = getEnumAttributeInfo(enumClass, targetExpr, context);
          return info != null && info.attributeKind == EnumAttributeKind.MEMBER;
        }),
        Stream.of(enumClass.getNestedClasses()).filter(cls -> isEnumMember(cls, context)),
        Stream.of(enumClass.getMethods()).filter(method -> isEnumMember(method, context))
      )
      .map(element -> {
        String name = element.getName();
        return name != null ? PyLiteralType.enumMember(enumClass, name) : null;
      });
  }

  /**
   * The names that the {@code _ignore_} attribute of {@code enumClass} lists. The metaclass removes them from the
   * class, so they are no members. The value is a list or a tuple of names, or one string that holds the names
   * separated by a space or a comma.
   */
  @ApiStatus.Internal
  public static @NotNull Set<String> getIgnoredNames(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    return PyUtil.getParameterizedCachedValue(enumClass, context, ctx -> computeIgnoredNames(enumClass, ctx));
  }

  private static @NotNull Set<String> computeIgnoredNames(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    PyTargetExpression ignoreAttribute = enumClass.findClassAttribute("_ignore_", false, context);
    if (ignoreAttribute == null || !context.maySwitchToAST(ignoreAttribute)) return Collections.emptySet();
    PyExpression value = PyPsiUtils.flattenParens(ignoreAttribute.findAssignedValue());

    String names = PyEvaluator.evaluate(value, String.class);
    if (names != null) {
      return Arrays.stream(names.replace(',', ' ').split(" ")).map(String::trim).filter(n -> !n.isEmpty())
        .collect(Collectors.toSet());
    }
    if (value instanceof PySequenceExpression sequence) {
      return Arrays.stream(sequence.getElements()).map(element -> PyEvaluator.evaluate(element, String.class))
        .filter(Objects::nonNull).collect(Collectors.toSet());
    }
    return Collections.emptySet();
  }

  @ApiStatus.Internal
  public static @Nullable EnumAttributeInfo getEnumAttributeInfo(@NotNull PyClass enumClass,
                                                                 @NotNull PyTargetExpression targetExpression,
                                                                 @NotNull TypeEvalContext context) {
    assert isCustomEnum(enumClass, context);

    var name = targetExpression.getName();
    var protection = targetExpression.getProtectionLevel();
    if (protection == ProtectionLevel.PRIVATE || name == null || isSunder(name) || isDunder(name)) return null;
    if (getIgnoredNames(enumClass, context).contains(name)) return null;

    if (context.maySwitchToAST(targetExpression)) {
      PyExpression value = targetExpression.findAssignedValue();
      if (value == null) return null;

      // An alias names another member in the class body, as in `R = RED`
      if (PyPsiUtils.flattenParens(value) instanceof PyReferenceExpression referenceExpression) {
        PsiElement aliased = resolveInEnumClassBody(referenceExpression, enumClass, context);
        PyLiteralType aliasedMemberType = aliased != null ? getEnumMemberType(aliased, context) : null;
        if (aliasedMemberType != null) {
          return new EnumAttributeInfo(aliasedMemberType, EnumAttributeKind.MEMBER_ALIAS);
        }
      }

      // Framework enums (e.g. Django Choices) transform the declaration before constructing the member: their
      // metaclass/constructor consumes extra tuple elements such as a trailing label. Let a provider model that so
      // the resulting member value type is consistent across the inspection, the `value` attribute, and completion.
      for (var provider : PyEnumMemberDeclarationProvider.EP_NAME.getExtensionList()) {
        Ref<PyType> transformed = provider.getMemberValueType(enumClass, value, context);
        if (transformed != null) {
          return getEnumAttributeInfo(enumClass, transformed.get(), context);
        }
      }

      var type = context.getType(value);
      return getEnumAttributeInfo(enumClass, type, context);
    }
    else {
      if (!targetExpression.hasAssignedValue()) return null;

      // Handle enum.member(), enum.nonmember()
      PyTargetExpressionStub stub = targetExpression.getStub();
      PyEnumAttributeStub attributeStub = stub != null
                                          ? stub.getCustomStub(PyEnumAttributeStub.class)
                                          : new PyEnumAttributeStubType().createStub(targetExpression);
      if (attributeStub != null) {
        PyLiteralKind literalKind = attributeStub.getLiteralKind();
        PyType type = literalKind != null ? PyUtil.convertToType(literalKind, PyBuiltinCache.getInstance(targetExpression)) : PyAnyType.getUnknown();
        return new EnumAttributeInfo(type, attributeStub.isMember() ? EnumAttributeKind.MEMBER : EnumAttributeKind.NONMEMBER);
      }

      // Handle enum.auto()
      QualifiedName calleeName = targetExpression.getCalleeName();
      if (calleeName != null) {
        PsiElement resolved = ContainerUtil.getFirstItem(PyResolveUtil.resolveQualifiedNameInScope(calleeName, enumClass, context));
        if (resolved instanceof PyTypedElement) {
          PyType resolvedType = context.getType((PyTypedElement)resolved);
          if (resolvedType instanceof PyClassType && PyNames.TYPE_ENUM_AUTO.equals(((PyClassType)resolvedType).getClassQName())) {
            return getEnumAttributeInfo(enumClass, resolvedType, context);
          }
        }
      }

      QualifiedName assignedQName = targetExpression.getAssignedQName();
      if (assignedQName != null) {
        PsiElement resolved = ContainerUtil.getFirstItem(PyResolveUtil.resolveQualifiedNameInScope(assignedQName, enumClass, context));
        PyType type = resolved instanceof PyTypedElement ? context.getType((PyTypedElement)resolved) : PyAnyType.getUnknown();
        return getEnumAttributeInfo(enumClass, type, context);
      }

      PyLiteralKind literalKind = stub != null
                                  ? stub.getAssignedLiteralKind()
                                  : PyLiteralKind.fromExpression(targetExpression.findAssignedValue());
      if (literalKind == null) {
        return new EnumAttributeInfo(PyAnyType.getUnknown(), EnumAttributeKind.MEMBER);
      }
      PyType type = null;
      if (PyLiteralType.inferLiteralTypeForLiteralExpressions()) {
        String literalValue = stub != null
                              ? stub.getAssignedLiteralValue()
                              : PyTargetExpressionImpl.getAssignedLiteralValueText(targetExpression.findAssignedValue());
        if (literalValue != null) {
          type = PyLiteralType.fromLiteralKind(targetExpression, literalKind, literalValue);
        }
      }
      if (type == null) {
        type = PyUtil.convertToType(literalKind, PyBuiltinCache.getInstance(targetExpression));
      }
      return new EnumAttributeInfo(type, EnumAttributeKind.MEMBER);
    }
  }

  private static @NotNull EnumAttributeInfo getEnumAttributeInfo(@NotNull PyClass enumClass,
                                                                 @Nullable PyType type,
                                                                 @NotNull TypeEvalContext context) {
    Boolean isMember = null;
    if (type instanceof PyClassType genericType && genericType.isParameterized()) {
      if (PyNames.TYPE_ENUM_MEMBER.equals(genericType.getClassQName())) {
        type = ContainerUtil.getOnlyItem(genericType.getTypeArguments());
        isMember = true;
      }
      if (PyNames.TYPE_ENUM_NONMEMBER.equals(genericType.getClassQName())) {
        type = ContainerUtil.getOnlyItem(genericType.getTypeArguments());
        isMember = false;
      }
    }
    if (type instanceof PyClassType classType && PyNames.TYPE_ENUM_AUTO.equals(classType.getClassQName())) {
      type = getEnumAutoValueType(enumClass, context);
    }

    if (isMember == null) {
      isMember = true;
      if (type != null) {
        if (type.getDeclarationElement() instanceof PyCallable) {
          isMember = false;
        }
        else {
          boolean isDescriptor = !ContainerUtil.isEmpty(
            type.resolveMember(PyNames.DUNDER_GET, null, AccessDirection.READ, PyResolveContext.defaultContext(context)));
          if (isDescriptor) {
            isMember = false;
          }
        }
      }
    }

    EnumAttributeKind attributeKind;
    if (isMember) {
      attributeKind = type instanceof PyLiteralType literalType && literalType.getPyClass().equals(enumClass)
                      ? EnumAttributeKind.MEMBER_ALIAS
                      : EnumAttributeKind.MEMBER;
    }
    else {
      attributeKind = EnumAttributeKind.NONMEMBER;
    }
    return new EnumAttributeInfo(type, attributeKind);
  }

  private static @Nullable PyType getEnumAutoValueType(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    PyFunction generateNextValueMethod = enumClass.findMethodByName("_generate_next_value_", true, context);
    if (generateNextValueMethod != null) {
      // Ignore 'Enum._generate_next_value_' as its declared return type is 'Any' in the typeshed stubs.
      PyClass containingClass = generateNextValueMethod.getContainingClass();
      if (containingClass != null && !PyNames.TYPE_ENUM.equals(containingClass.getQualifiedName())) {
        return context.getReturnType(generateNextValueMethod);
      }
    }
    final PyType intType = PyBuiltinCache.getInstance(enumClass).getIntType();
    return intType != null ? intType : PyAnyType.getUnknown();
  }

  @ApiStatus.Internal
  public record EnumAttributeInfo(@Nullable PyType assignedValueType, @NotNull EnumAttributeKind attributeKind) {
  }

  @ApiStatus.Internal
  public enum EnumAttributeKind {
    MEMBER,
    MEMBER_ALIAS,
    NONMEMBER
  }

  private static boolean isEnumMember(@NotNull PyDecoratable decoratable, @NotNull TypeEvalContext context) {
    return PyKnownDecoratorUtil.getKnownDecorators(decoratable, context).contains(PyKnownDecorator.ENUM_MEMBER);
  }

  private static @Nullable PyType getEnumAutoConstructorType(@NotNull PsiElement target,
                                                             @NotNull TypeEvalContext context,
                                                             @Nullable PsiElement anchor) {
    if (target instanceof PyClass &&
        PyNames.TYPE_ENUM_AUTO.equals(((PyClass)target).getQualifiedName()) &&
        anchor instanceof PyCallExpression) {
      PyClassLikeType classType = as(context.getType((PyTypedElement)target), PyClassLikeType.class);
      if (classType != null) {
        return new PyCallableTypeImpl(Collections.emptyList(), classType.toInstance());
      }
    }
    return null;
  }

  /**
   * Returns the <em>nominal</em> value type of an enum, derived from its base classes: {@code int} for
   * {@code IntEnum}/{@code IntFlag}/{@code Flag} (and plain {@code int} mixins), {@code str} for {@code StrEnum}
   * (and plain {@code str} mixins), {@code bytes}/{@code float} for the respective mixins, and otherwise the union
   * of the members' assigned value types. This is the type members are checked against (an {@code IntEnum} member
   * must be an {@code int}), and the fallback for {@code .value} access on enums that declare no members.
   */
  @ApiStatus.Internal
  public static @Nullable PyType getEnumValueType(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    PyType mixinValueType = getEnumMixinValueType(enumClass, context);
    if (mixinValueType != null) {
      return mixinValueType;
    }
    List<PyType> memberValueTypes = getEnumMemberValueTypes(enumClass, context);
    if (memberValueTypes.isEmpty()) {
      return PyBuiltinCache.getInstance(enumClass).getObjectType();
    }
    // The union collapses to the common type for homogeneous enums (e.g. 'int') and widens to e.g. 'int | str' for
    // heterogeneous ones, instead of incorrectly reporting just the first member's type.
    return PyUnionType.unionOrUnknown(memberValueTypes);
  }

  /**
   * The primitive value type contributed by an enum's data-type mixin (e.g. {@code int} for {@code IntEnum}/{@code IntFlag},
   * {@code str} for {@code StrEnum} or a {@code str}-mixed enum), or {@code null} if the enum has no such mixin. Such a
   * mixin constructs the member via {@code DataType(*value)}, so a (possibly transformed) tuple value collapses to a scalar.
   */
  @ApiStatus.Internal
  public static @Nullable PyType getEnumMixinValueType(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    PyBuiltinCache cache = PyBuiltinCache.getInstance(enumClass);

    if (enumClass.isSubclass("enum.IntEnum", context) ||
        enumClass.isSubclass("enum.IntFlag", context) ||
        enumClass.isSubclass("enum.Flag", context)) {
      return cache.getIntType();
    }
    if (enumClass.isSubclass("enum.StrEnum", context)) {
      return cache.getStrType();
    }
    if (enumClass.isSubclass(PyNames.FQN.STR, context)) {
      return cache.getStrType();
    }
    if (enumClass.isSubclass(PyNames.FQN.INT, context)) {
      return cache.getIntType();
    }
    if (enumClass.isSubclass(PyNames.FQN.BYTES, context)) {
      return cache.getBytesType(LanguageLevel.forElement(enumClass));
    }
    if (enumClass.isSubclass(PyNames.FQN.FLOAT, context)) {
      return cache.getFloatType();
    }
    return null;
  }

  /**
   * Whether code outside the {@code enum} module builds the member values of {@code enumClass}.
   * This is a custom {@code __new__} of the enum, or the metaclass of Django choices, which drops the label of a member.
   * Then a member value need not have the data type of the enum.
   * Another metaclass passes the declaration on unchanged, as far as the type checker can tell.
   * An enum that a {@link PyEnumMemberDeclarationProvider} models does not count.
   */
  @ApiStatus.Internal
  public static boolean hasCustomMemberConstruction(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    for (var provider : PyEnumMemberDeclarationProvider.EP_NAME.getExtensionList()) {
      if (provider.isApplicable(enumClass, context)) return false;
    }
    PyFunction newMethod = enumClass.findMethodByName(PyNames.NEW, true, context);
    // Only an enum builds its members itself. A `__new__` of a plain mixin is the data type, and its value is checked.
    if (isCustomEnumMachinery(newMethod) && isEnum(Objects.requireNonNull(newMethod).getContainingClass(), context)) return true;
    return enumClass.getMetaClassType(true, context) instanceof PyClassType metaClassType &&
           metaClassType.getPyClass().isSubclass(DJANGO_CHOICES_TYPE, context);
  }

  private static final String DJANGO_CHOICES_TYPE = "django.db.models.enums.ChoicesType";

  private static boolean isCustomEnumMachinery(@Nullable PyFunction method) {
    PyClass cls = method != null ? method.getContainingClass() : null;
    if (cls == null || PyBuiltinCache.getInstance(cls).isBuiltin(cls)) return false;
    String qualifiedName = cls.getQualifiedName();
    return qualifiedName == null || !qualifiedName.startsWith("enum.");
  }

  /**
   * Returns the type of the {@code value} attribute accessed on an enum member. A member that resolves to a specific
   * declaration keeps its precise {@link PyLiteralType literal} value, e.g. {@code I.a.value} is {@code Literal[1]}.
   * Without such a member, the "specific" enum types ({@code IntEnum}, {@code StrEnum}) and plain {@code Enum}s keep
   * the union of all members' literals, e.g. {@code i.value} for a general {@code i: I} is {@code Literal[1, 2]}.
   * {@code Flag}/{@code IntFlag} (whose values combine bitwise), enums pinned by a plain builtin mixin (e.g.
   * {@code class C(str, Enum)}), and enums without members keep the nominal value type.
   */
  private static @Nullable PyType getEnumMemberValueType(@NotNull PyClass enumClass,
                                                         @Nullable String memberName,
                                                         @NotNull TypeEvalContext context) {
    // A data type other than a builtin one constructs the member from the declaration, e.g. a namedtuple base turns
    // `POINT = 10, 20` into `Point(10, 20)`, so the value is an instance of that base and not the declared tuple.
    PyType dataTypeValueType = getEnumDataTypeValueType(enumClass, context);
    if (dataTypeValueType != null) {
      return dataTypeValueType;
    }
    // For a specific member, prefer its own (possibly transformed) value type so literals are preserved,
    // e.g. `MyIntChoices.OK.value` is `Literal[1]`, not the widened `int` from the data-type mixin.
    PyTargetExpression memberExpr = memberName != null ? enumClass.findClassAttribute(memberName, false, context) : null;
    if (memberExpr != null) {
      EnumAttributeInfo attributeInfo = getEnumAttributeInfo(enumClass, memberExpr, context);
      if (attributeInfo != null && attributeInfo.attributeKind == EnumAttributeKind.MEMBER) {
        return attributeInfo.assignedValueType;
      }
    }
    if (hasNominalValueType(enumClass, context)) {
      return getEnumValueType(enumClass, context);
    }
    List<PyType> memberValueTypes = getEnumMemberValueTypes(enumClass, context);
    if (memberValueTypes.isEmpty()) {
      return getEnumValueType(enumClass, context);
    }
    // The union collapses to the common type for homogeneous enums (e.g. 'int') and widens to e.g. 'int | str' for
    // heterogeneous ones, instead of incorrectly reporting just the first member's type.
    return PyUnionType.unionOrUnknown(memberValueTypes);
  }

  /**
   * The value type of an enum whose data type is a named tuple, as in {@code class Points(Point, Enum)}.
   * The {@code __new__} of the named tuple builds each member from the declaration, so {@code Points.POINT.value}
   * is a {@code Point} and not the declared tuple. Returns {@code null} for an enum without such a base.
   */
  private static @Nullable PyType getEnumDataTypeValueType(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    if (getEnumMixinValueType(enumClass, context) != null) return null;
    for (PyClassLikeType ancestorType : enumClass.getAncestorTypes(context)) {
      // An enum base without members can derive from the named tuple too, but the member is built by the named tuple
      if (ancestorType instanceof PyClassType classType && !isEnum(classType.getPyClass(), context) &&
          PyNamedTupleTypeProvider.Helper.INSTANCE.isNamedTuple(classType, context)) {
        return classType.toInstance();
      }
    }
    return null;
  }

  /**
   * Whether an enum member's {@code value} keeps its nominal type rather than the union of the members' literals:
   * {@code Flag}/{@code IntFlag} (values combine bitwise) and enums with a plain builtin mixin base other than
   * {@code IntEnum}/{@code StrEnum} (e.g. {@code class C(str, Enum)}, {@code bytes}/{@code float} mixins).
   */
  private static boolean hasNominalValueType(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    return enumClass.isSubclass(PyNames.FQN.ENUM_FLAG, context) ||
           enumClass.isSubclass(PyNames.FQN.BYTES, context) ||
           enumClass.isSubclass(PyNames.FQN.FLOAT, context) ||
           enumClass.isSubclass(PyNames.FQN.STR, context) && !enumClass.isSubclass("enum.StrEnum", context) ||
           enumClass.isSubclass(PyNames.FQN.INT, context) && !enumClass.isSubclass("enum.IntEnum", context);
  }

  /**
   * The value types of the enum's declared MEMBERS, in declaration order. Non-members such as helpers and descriptors
   * are left out. The list is empty when the enum declares no member.
   */
  private static @NotNull List<PyType> getEnumMemberValueTypes(@NotNull PyClass enumClass, @NotNull TypeEvalContext context) {
    List<PyType> memberValueTypes = new ArrayList<>();
    for (PyTargetExpression targetExpr : enumClass.getClassAttributes()) {
      EnumAttributeInfo attributeInfo = getEnumAttributeInfo(enumClass, targetExpr, context);
      if (attributeInfo != null && attributeInfo.attributeKind == EnumAttributeKind.MEMBER) {
        memberValueTypes.add(attributeInfo.assignedValueType);
      }
    }
    return memberValueTypes;
  }

  private static @Nullable PyType getEnumNameType(@NotNull PsiElement referenceTarget,
                                                  @NotNull TypeEvalContext context,
                                                  @Nullable PsiElement anchor) {
    if (!(anchor instanceof PyReferenceExpression anchorExpr) || !context.maySwitchToAST(anchor)) {
      return null;
    }
    final PyExpression qualifier = anchorExpr.getQualifier();
    if (qualifier == null) {
      return null;
    }
    return getEnumNameType(context.getType(qualifier), referenceTarget, context);
  }

  private static @Nullable PyType getEnumNameType(@Nullable PyType qualifierType,
                                                  @NotNull PsiElement anchor,
                                                  @NotNull TypeEvalContext context) {
    // E.g. Literal[MyEnum.A, MyEnum.B].name -> Literal["A", "B"]
    if (qualifierType instanceof PyUnionType unionType) {
      List<PyType> memberNameTypes = new ArrayList<>();
      for (PyType member : unionType.getMembers()) {
        PyType memberNameType = getEnumNameType(member, anchor, context);
        if (memberNameType == null) {
          return null;
        }
        memberNameTypes.add(memberNameType);
      }
      return PyUnionType.unionOrUnknown(memberNameTypes);
    }
    // A specific enum member (e.g. MyEnum.A) carries its name as a literal value -> Literal["A"]
    if (qualifierType instanceof PyLiteralType literalType && literalType.getEnumMemberName() != null) {
      return PyLiteralType.stringLiteral(anchor, literalType.getEnumMemberName());
    }
    // A plain enum-typed value (e.g. a parameter of type MyEnum) -> the union of all member names.
    // Flag enums are excluded because their composite members have a 'None' name.
    if (qualifierType instanceof PyClassType enumType) {
      PyClass enumClass = enumType.getPyClass();
      if (isCustomEnum(enumClass, context) && !enumClass.isSubclass(PyNames.TYPE_ENUM_FLAG, context)) {
        List<PyType> memberNameTypes = getEnumMembers(enumClass, context)
          .map(PyLiteralType::getEnumMemberName)
          .filter(Objects::nonNull)
          .map(memberName -> (PyType)PyLiteralType.stringLiteral(anchor, memberName))
          .filter(Objects::nonNull)
          .collect(Collectors.toList());
        if (!memberNameTypes.isEmpty()) {
          return PyUnionType.unionOrUnknown(memberNameTypes);
        }
      }
    }
    return null;
  }

  /**
   * Returns the type of {@code Enum.__members__}, a read-only mapping from each member name to the member itself, e.g. for
   * {@code class Color(Enum): red = 1; green = 2} it is {@code MappingProxyType[Literal["red", "green"], Literal[Color.red, Color.green]]}.
   */
  private static @Nullable Ref<PyType> getEnumMembersMappingType(@NotNull PsiElement referenceTarget,
                                                                 @Nullable PsiElement anchor,
                                                                 @NotNull TypeEvalContext context) {
    if (!(anchor instanceof PyReferenceExpression anchorExpr) || !context.maySwitchToAST(anchor)) {
      return null;
    }
    final PyExpression qualifier = anchorExpr.getQualifier();
    if (qualifier == null) {
      return null;
    }
    final PyClassType enumType = as(context.getType(qualifier), PyClassType.class);
    if (enumType == null) {
      return null;
    }
    final PyClass enumClass = enumType.getPyClass();
    if (!isCustomEnum(enumClass, context)) {
      return null;
    }

    final List<PyType> memberNameTypes = new ArrayList<>();
    final List<PyType> memberTypes = new ArrayList<>();
    getEnumMembers(enumClass, context)
      .filter(Objects::nonNull)
      .forEach(member -> {
        final String memberName = member.getEnumMemberName();
        final PyLiteralType memberNameType = memberName != null ? PyLiteralType.stringLiteral(referenceTarget, memberName) : null;
        if (memberNameType != null) {
          memberNameTypes.add(memberNameType);
          memberTypes.add(member);
        }
      });

    final var builtins = PyBuiltinCache.getInstance(referenceTarget);
    final PyType keyType = memberTypes.isEmpty() ? builtins.getStrType() : PyUnionType.unionOrUnknown(memberNameTypes);
    final PyType valueType = memberTypes.isEmpty() ? getEnumValueType(enumClass, context) : PyUnionType.unionOrUnknown(memberTypes);

    final PyCollectionTypeImpl mappingType =
      PyCollectionTypeImpl.createTypeByQName(
        referenceTarget, "types.MappingProxyType", false, Arrays.asList(keyType, valueType));
    return mappingType != null ? Ref.create(mappingType) : null;
  }

  @Override
  public @Nullable Ref<PyType> getCallType(@NotNull PyFunction function,
                                           @NotNull PyCallSiteExpression callSite,
                                           @NotNull TypeEvalContext context) {
    final String qname = PyNames.FQN.unqualifyBuiltinName(function.getQualifiedName());
    if (qname != null) {
      if ("tuple.__new__".equals(qname) && callSite instanceof PyCallExpression) {
        return getTupleInitializationType((PyCallExpression)callSite, context);
      }
      else if ("tuple.__add__".equals(qname) && callSite instanceof PyBinaryExpression) {
        return getTupleConcatenationResultType((PyBinaryExpression)callSite, context);
      }
      else if ("tuple.__mul__".equals(qname) && callSite instanceof PyBinaryExpression) {
        return getTupleMultiplicationResultType((PyBinaryExpression)callSite, context);
      }
      else if ("object.__new__".equals(qname) && callSite instanceof PyCallExpression) {
        // TODO (PY-89087): remove
        final PyExpression firstArgument = ((PyCallExpression)callSite).getArgument(0, PyExpression.class);
        final PyClassLikeType classLikeType = as(firstArgument != null ? context.getType(firstArgument) : null, PyClassLikeType.class);
        return classLikeType != null ? Ref.create(classLikeType.toInstance()) : null;
      }
      else if ("functools.partial.__new__".equals(qname) && callSite instanceof PyCallExpression callExpression) {
        return getFunctoolsPartialType(callExpression, context);
      }
    }

    return null;
  }

  private static @Nullable Ref<PyType> getTupleMultiplicationResultType(@NotNull PyBinaryExpression multiplication,
                                                                        @NotNull TypeEvalContext context) {
    final PyTupleType leftTupleType = as(context.getType(multiplication.getLeftExpression()), PyTupleType.class);
    if (leftTupleType == null) {
      return null;
    }

    PyExpression rightExpression = multiplication.getRightExpression();
    if (rightExpression instanceof PyReferenceExpression) {
      final PsiElement target = ((PyReferenceExpression)rightExpression).getReference().resolve();
      if (target instanceof PyTargetExpression) {
        rightExpression = ((PyTargetExpression)target).findAssignedValue();
      }
    }

    if (rightExpression instanceof PyNumericLiteralExpression && ((PyNumericLiteralExpression)rightExpression).isIntegerLiteral()) {
      if (leftTupleType.isHomogeneous()) {
        return Ref.create(leftTupleType);
      }

      final int multiplier = ((PyNumericLiteralExpression)rightExpression).getBigIntegerValue().intValue();
      final int originalSize = leftTupleType.getElementCount();
      // Heuristic
      if (originalSize * multiplier <= 20) {
        final PyType[] elementTypes = new PyType[leftTupleType.getElementCount() * multiplier];
        for (int i = 0; i < multiplier; i++) {
          for (int j = 0; j < originalSize; j++) {
            elementTypes[i * originalSize + j] = leftTupleType.getElementType(j);
          }
        }
        return Ref.create(PyTupleType.create(multiplication, Arrays.asList(elementTypes)));
      }
    }

    return null;
  }

  private static @Nullable Ref<PyType> getTupleConcatenationResultType(@NotNull PyBinaryExpression addition,
                                                                       @NotNull TypeEvalContext context) {
    if (addition.getRightExpression() != null) {
      final PyTupleType leftTupleType = as(context.getType(addition.getLeftExpression()), PyTupleType.class);
      final PyTupleType rightTupleType = as(context.getType(addition.getRightExpression()), PyTupleType.class);

      if (leftTupleType != null && rightTupleType != null) {
        if (leftTupleType.isHomogeneous() || rightTupleType.isHomogeneous()) {
          // We may try to find the common type of elements of two homogeneous tuple as an alternative
          return null;
        }

        final List<PyType> newElementTypes = ContainerUtil.concat(leftTupleType.getElementTypes(),
                                                                  rightTupleType.getElementTypes());
        return Ref.create(PyTupleType.create(addition, newElementTypes));
      }
    }

    return null;
  }

  private static @Nullable Ref<PyType> getTupleInitializationType(@NotNull PyCallExpression call, @NotNull TypeEvalContext context) {
    final PyExpression[] arguments = call.getArguments();

    if (arguments.length != 1) return null;

    final PyExpression argument = arguments[0];
    final PyType argumentType = context.getType(argument);

    if (argumentType instanceof PyTupleType) {
      return Ref.create(argumentType);
    }
    else if (argumentType instanceof PyClassType classType && classType.isParameterized()) {
      final PyType iteratedItemType = classType.getIteratedItemType();
      return Ref.create(PyTupleType.createHomogeneous(call, iteratedItemType));
    }

    return null;
  }

  private static @Nullable Ref<PyType> getFunctoolsPartialType(@NotNull PyCallExpression call,
                                                               @NotNull TypeEvalContext context) {
    PyExpression[] callArgs = call.getArguments();
    if (callArgs.length == 0) return null;

    if (!(context.getType(callArgs[0]) instanceof PyCallableType callableType)) return null;

    List<PyCallableParameter> originalParams = callableType.getParameters(context);
    if (originalParams == null) return null;

    List<PyExpression> providedArguments = List.of(callArgs).subList(1, callArgs.length);
    PyArgumentsMapping mapping = PyCallExpressionHelper.mapArguments(call, providedArguments, callableType, context);
    Set<PyCallableParameter> boundParameters = new HashSet<>(mapping.getMappedParameters().values());
    List<PyCallableParameter> remaining = new ArrayList<>();
    for (PyCallableParameter param : originalParams) {
      if (!(param.isPositionalContainer() || param.isKeywordContainer()) && boundParameters.contains(param)) {
        continue;
      }
      remaining.add(param);
    }

    return Ref.create(new PyCallableTypeImpl(cleanupSeparators(remaining), callableType.getReturnType(context)));
  }

  private static @NotNull List<PyCallableParameter> cleanupSeparators(@NotNull List<PyCallableParameter> params) {
    List<PyCallableParameter> result = new ArrayList<>(params);

    // Remove '/' if it's the first parameter (no positional-only params precede it)
    if (!result.isEmpty() && result.getFirst().isPositionOnlySeparator()) {
      result.removeFirst();
    }

    // Remove '*' if it's the last parameter, or second-to-last when '**kwargs' is last
    int starIdx = result.size() - 1;
    if (starIdx >= 0 && result.get(starIdx).isKeywordContainer()) {
      starIdx--;
    }
    if (starIdx >= 0 && result.get(starIdx).isKeywordOnlySeparator()) {
      result.remove(starIdx);
    }

    return result;
  }

  @Override
  public @Nullable PyType getContextManagerVariableType(@NotNull PyClass contextManager,
                                                        @NotNull PyExpression withExpression,
                                                        @NotNull TypeEvalContext context) {
    if ("contextlib.closing".equals(contextManager.getQualifiedName()) && withExpression instanceof PyCallExpression) {
      PyExpression closee = ((PyCallExpression)withExpression).getArgument(0, PyExpression.class);
      if (closee != null) {
        return context.getType(closee);
      }
    }
    final String name = contextManager.getName();
    if ("FileIO".equals(name) || "TextIOWrapper".equals(name) || "IOBase".equals(name) || "_IOBase".equals(name)) {
      return context.getType(withExpression);
    }
    return null;
  }
}
