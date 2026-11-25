// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.stdlib

import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.codeInsight.DataclassParameterArgumentMapping
import com.jetbrains.python.codeInsight.PyDataclassCopyFunction
import com.jetbrains.python.codeInsight.PyDataclassParameters
import com.jetbrains.python.codeInsight.parseDataclassParameters
import com.jetbrains.python.codeInsight.stdlib.PyDataclassNames.Dataclasses
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.stubs.PyDataclassStub
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.TypeEvalContext

@Suppress("NullableBooleanElvis")
internal object PyStdlibDataclassResolver : PyDataclassResolver {
  override val omittedDefaultQualifiedNames: Set<String> = Dataclasses.OMITTED_DEFAULTS

  override fun resolveClassParameters(
    pyClass: PyClass,
    stub: PyDataclassStub,
    type: PyDataclassParameters.Type,
    argumentMapping: DataclassParameterArgumentMapping?,
    context: TypeEvalContext,
  ): PyDataclassParameters? {
    if (stub.type != PyStdlibDataclassType.name) return null
    return PyDataclassParameters(
      init = stub.initValue() ?: true,
      repr = stub.reprValue() ?: true,
      eq = stub.eqValue() ?: true,
      order = stub.orderValue() ?: false,
      unsafeHash = stub.unsafeHashValue() ?: false,
      frozen = stub.frozenValue() ?: false,
      matchArgs = stub.matchArgsValue() ?: true,
      kwOnly = stub.kwOnly() ?: false,
      slots = stub.slotsValue() ?: false,
      initArgument = argumentMapping?.initArgument,
      reprArgument = argumentMapping?.reprArgument,
      eqArgument = argumentMapping?.eqArgument,
      orderArgument = argumentMapping?.orderArgument,
      unsafeHashArgument = argumentMapping?.unsafeHashArgument,
      frozenArgument = argumentMapping?.frozenArgument,
      matchArgsArgument = argumentMapping?.matchArgsArgument,
      kwOnlyArgument = argumentMapping?.kwOnlyArgument,
      slotsArgument = argumentMapping?.slotsArgument,
      others = argumentMapping?.others ?: emptyMap(),
      type = type,
      fieldSpecifiers = listOf(QualifiedName.fromDottedString(Dataclasses.DATACLASSES_FIELD)),
    )
  }

  override fun copyFunctions(): List<PyDataclassCopyFunction> = listOf(
    PyDataclassCopyFunction(QualifiedName.fromDottedString(Dataclasses.DATACLASSES_REPLACE), "obj"),
  )

  /**
   * The generated `__setattr__` and `__delattr__` of a frozen dataclass reject every name on an instance of the
   * dataclass itself, but only the dataclass fields on an instance of a subclass that is not a dataclass.
   * A frozen dataclass of another framework above it rejects every name, because the generated methods delegate to it.
   */
  override fun isFrozenAttribute(cls: PyClass, name: String, context: TypeEvalContext): Boolean {
    if (!isFrozenInstance(cls, context)) return false
    if (parseDataclassParameters(cls, context) != null) return true
    val dataclassAncestors = cls.getAncestorClasses(context).mapNotNull { ancestor ->
      parseDataclassParameters(ancestor, context)?.let { ancestor to it }
    }
    if (dataclassAncestors.any { (_, parameters) -> parameters.frozen == true && parameters.type.resolver != this }) return true
    return dataclassAncestors.any { (ancestor, parameters) ->
      parameters.type.resolver == this &&
      ancestor.findClassAttribute(name, false, context)?.let { isDataclassField(it, context) } == true
    }
  }

  /** An annotated class attribute is a field, unless it is a `ClassVar`, an `InitVar` or the `KW_ONLY` marker. */
  private fun isDataclassField(attribute: PyTargetExpression, context: TypeEvalContext): Boolean {
    if (attribute.annotationValue == null || PyTypingTypeProvider.isClassVar(attribute, context)) return false
    val classQName = (context.getType(attribute) as? PyClassType)?.classQName
    return classQName != Dataclasses.DATACLASSES_INITVAR && classQName != Dataclasses.DATACLASSES_KW_ONLY
  }

  /** Name of the special post-init hook Python calls after `__init__`. */
  override fun postInitFunctionName(): String = Dataclasses.DUNDER_POST_INIT
}
