// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.typing

import com.jetbrains.python.PyNames
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyKnownDecorator.TYPING_RUNTIME_CHECKABLE
import com.jetbrains.python.psi.PyKnownDecorator.TYPING_RUNTIME_CHECKABLE_EXT
import com.jetbrains.python.psi.PyKnownDecorator.TYPING_RUNTIME_EXT
import com.jetbrains.python.psi.PyKnownDecoratorUtil
import com.jetbrains.python.psi.PyPossibleClassMember
import com.jetbrains.python.psi.PyPsiFacade
import com.jetbrains.python.psi.PyTypeParameter
import com.jetbrains.python.psi.impl.PyCallExpressionHelper
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyClassLikeType
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyClassTypeImpl
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeMember
import com.jetbrains.python.psi.types.PyTypeUtil
import com.jetbrains.python.psi.types.PyTypedDictType
import com.jetbrains.python.psi.types.TaintTrackingCache
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus
import java.util.Collections


fun PyClassLikeType.isProtocol(context: TypeEvalContext): Boolean = containsProtocol(getSuperClassTypes(context))

fun PyClass.isProtocol(context: TypeEvalContext): Boolean = containsProtocol(getSuperClassTypes(context))

/** Whether this type is a callback protocol: a protocol whose only member is `__call__`. */
@ApiStatus.Internal
fun PyClassLikeType.isCallbackProtocol(context: TypeEvalContext): Boolean =
  isProtocol(context) && getAllProtocolMembers(context).map { it.name }.toSet() == setOf(PyNames.CALL)

/** The protocol members of this protocol and of each protocol ancestor, one member for each name. */
internal fun PyClassLikeType.getAllProtocolMembers(context: TypeEvalContext): List<PyTypeMember> =
  // getProtocolMembers looks only one level up, so read the members of each protocol ancestor too
  getProtocolChain(context).flatMap { it.getProtocolMembers(context) }.distinctBy { it.name }.toList()

/** This type and each of its ancestors that is a protocol. */
internal fun PyClassLikeType.getProtocolChain(context: TypeEvalContext): Sequence<PyClassLikeType> =
  sequenceOf(this) + getAncestorTypes(context).asSequence().filterNotNull().filter { it.isProtocol(context) }

/**
 * Whether this type is an instance of a [callback protocol][isCallbackProtocol] with one signature. An overloaded
 * `__call__` has more than one signature, so it does not count.
 */
@ApiStatus.Internal
fun PyClassType.isCallbackProtocolInstance(context: TypeEvalContext): Boolean =
  !isDefinition && isCallbackProtocol(context) && findMember(PyNames.CALL, PyResolveContext.defaultContext(context)).size == 1

@ApiStatus.Internal
fun PyClassType.isRuntimeCheckable(context: TypeEvalContext): Boolean =
  PyKnownDecoratorUtil.knownDecoratorsOf(pyClass, context)
    .containsAny(TYPING_RUNTIME_CHECKABLE, TYPING_RUNTIME_CHECKABLE_EXT, TYPING_RUNTIME_EXT)

fun matchingProtocolDefinitions(expected: PyType?, actual: PyType?, context: TypeEvalContext): Boolean = expected is PyClassLikeType &&
                                                                                                         actual is PyClassLikeType &&
                                                                                                         expected.isDefinition &&
                                                                                                         actual.isDefinition &&
                                                                                                         expected.isProtocol(context) &&
                                                                                                         actual.isProtocol(context)

typealias ProtocolAndSubclassElements = Pair<PyTypeMember, List<PyTypeMember>>

/** The question that [inspectProtocolSubclass] answers for a protocol, and the key of its answer. */
internal val PROTOCOL_SUBCLASS_CACHE_KEY =
  TaintTrackingCache.CacheKey<List<ProtocolAndSubclassElements>>("protocolSubclass", TaintTrackingCache.ElementRetention.STRONG)

@ApiStatus.Internal
fun inspectProtocolSubclass(protocol: PyClassType, subclass: PyClassType, context: TypeEvalContext): List<ProtocolAndSubclassElements> =
  context.cacheReturn(PROTOCOL_SUBCLASS_CACHE_KEY, protocol to subclass, emptyList()) {
    computeProtocolSubclass(protocol, subclass, context)
  }

private fun computeProtocolSubclass(
  protocol: PyClassType,
  subclass: PyClassType,
  context: TypeEvalContext,
): List<ProtocolAndSubclassElements> {
  val resolveContext = PyResolveContext.defaultContext(context)
  val result = mutableListOf<Pair<PyTypeMember, List<PyTypeMember>>>()

  val protocolMembers = protocol.getProtocolMembers(context)

  for (protocolMember in protocolMembers) {
    when (val name = protocolMember.name) {
      null -> continue
      PyNames.CALL -> {
        // A class object matches a callable protocol through its constructor.
        // When the protocol type is a class object, match `__call__` against the `__call__` of the subclass instance.
        val callee = if (protocol.isDefinition) subclass.toInstance() else subclass
        val invokedMethods = if (callee.isDefinition) {
          callee.findMember(PyNames.INIT, resolveContext).ifEmpty { callee.findMember(PyNames.NEW, resolveContext) }
        }
        else {
          callee.findMember(PyNames.CALL, resolveContext)
        }
        if (invokedMethods.isNotEmpty()) {
          result.add(Pair(protocolMember, invokedMethods))
        }
        else {
          val callableType = PyCallExpressionHelper.createCallableFromClass(callee, resolveContext)
          val fallbackTypes = PyTypeUtil.getCallableItems(callableType).map { PyTypeMember(null, it) } // TODO null
          result.add(Pair(protocolMember, fallbackTypes))
        }
      }
      else -> {
        result.add(Pair(protocolMember, subclass.findProtocolMember(name, context)))
      }
    }
  }

  // The list is cached and shared by all callers
  return Collections.unmodifiableList(result)
}

private fun PyClassType.findProtocolMember(name: String, context: TypeEvalContext): List<PyTypeMember> {
  val resolveContext = PyResolveContext.defaultContext(context)
  if (this.isDefinition) {
    val metaClassType = this.getMetaClassType(context, true)
    if (metaClassType != null) {
      val memberInMetaClass = metaClassType.findMember(name, resolveContext)
      if (memberInMetaClass.isNotEmpty()) {
        return memberInMetaClass
      }
    }
  }
  val members = this.findMember(name, resolveContext)
  if (members.isEmpty() && this is PyTypedDictType) {
    // A TypedDict type is based on `dict`, but members such as `__required_keys__` belong to the TypedDict fallback class of typeshed
    val fallbackClass = PyPsiFacade.getInstance(pyClass.project).createClassByQName(TYPED_DICT_FALLBACK, pyClass) ?: return members
    return PyClassTypeImpl(fallbackClass, isDefinition).findMember(name, resolveContext)
  }
  return members
}

private const val TYPED_DICT_FALLBACK = "_typeshed._type_checker_internals.TypedDictFallback"

@ApiStatus.Internal
fun PyClassLikeType.getProtocolMembers(context: TypeEvalContext): List<PyTypeMember> {
  val resolveContext = PyResolveContext.defaultContext(context)
  val result = mutableListOf<PyTypeMember>()

  val superClassesMembers = toInstance().getSuperClassTypes(context)
    .filterNotNull()
    .filter { it.isProtocol(context) }
    .flatMap { it.toInstance().getAllMembers(resolveContext).asIterable() }
  val protocolMembers = toInstance().getAllMembers(resolveContext) + superClassesMembers


  for (protocolMember in protocolMembers) {
    val protocolElement = protocolMember.element ?: continue
    if (protocolElement is PyPossibleClassMember) {
      val cls = protocolElement.containingClass
      if (cls != null && !cls.isProtocol(context)) {
        continue
      }
    }
    if (protocolElement is PyTypeParameter) {
      continue
    }
    // An attribute that a method assigns through `self` is not a protocol member
    if (ScopeUtil.getScopeOwner(protocolElement) is PyFunction) {
      continue
    }

    val name = protocolMember.name
    if (name == null) continue
    if (name in ignoredNamesForProtocolMatching) continue
    result.add(protocolMember)
  }

  return result
}

private fun containsProtocol(types: List<PyClassLikeType?>) = types.any { type ->
  val classQName = type?.classQName
  PyTypingTypeProvider.PROTOCOL == classQName || PyTypingTypeProvider.PROTOCOL_EXT == classQName
}

private val ignoredNamesForProtocolMatching =
  setOf(PyNames.CLASS_GETITEM, PyNames.SLOTS, PyNames.NAME, PyNames.QUALNAME, PyNames.MODULE, PyNames.ANNOTATIONS)
