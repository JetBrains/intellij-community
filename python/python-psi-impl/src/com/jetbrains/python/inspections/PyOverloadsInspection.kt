// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.buildHtmlChunk
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.util.Processor
import com.intellij.util.containers.SortedList
import com.intellij.util.containers.sequenceOfNotNull
import com.intellij.util.containers.tail
import com.intellij.xml.util.XmlStringUtil
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.ast.PyAstFunction
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.codeInsight.typing.isProtocol
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyKnownDecorator
import com.jetbrains.python.psi.PyKnownDecoratorUtil
import com.jetbrains.python.psi.impl.PyClassImpl
import com.jetbrains.python.psi.types.PyCallableParameter
import com.jetbrains.python.psi.types.PyCallableParameterListTypeImpl
import com.jetbrains.python.psi.types.PyCallableParameterMapping
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PySelfType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyTypeChecker.collectGenerics
import com.jetbrains.python.psi.types.PyTypeMismatchExplanation
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.pyi.PyiFile
import com.jetbrains.python.pyi.PyiUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.util.EnumSet

@ApiStatus.Internal
class PyOverloadsInspection : PyInspection() {

  override fun buildVisitor(
    holder: ProblemsHolder,
    isOnTheFly: Boolean,
    session: LocalInspectionToolSession,
  ): PsiElementVisitor = Visitor(holder, PyInspectionVisitor.getContext(session))

  private class Visitor(holder: ProblemsHolder, context: TypeEvalContext) : PyInspectionVisitor(holder, context) {
    private val OVERLOADS_ANALYSIS_LIMIT = 30

    override fun visitPyClass(node: PyClass) {
      processScope(node) { node.visitMethods(it, false, myTypeEvalContext) }
    }

    override fun visitPyFile(node: PyFile) {
      processScope(node) { processor -> node.topLevelFunctions.forEach { processor.process(it) } }
    }

    private fun processScope(owner: ScopeOwner, processorUsage: (GroupingFunctionsByNameProcessor) -> Unit) {
      val processor = GroupingFunctionsByNameProcessor()
      processorUsage(processor)
      processor.result.values.forEach { processSameNameFunctions(owner, it) }
    }

    private fun processSameNameFunctions(owner: ScopeOwner, functions: List<PyFunction>) {
      val (overloads, implementations) = functions.partition { PyiUtil.isOverload(it, myTypeEvalContext) }

      if (overloads.isEmpty()) return

      if (overloads.size == 1) {
        registerProblem(overloads[0].nameIdentifier,
                        PyPsiBundle.message("INSP.overloads.at.least.two.overloads.must.be.present",
                                            if (owner is PyClass) 1 else 0))
      }

      val implementation = implementations.lastOrNull()

      checkClassMethodAndStaticMethodConsistency(overloads, implementation)

      checkOverrideAndFinal(overloads, implementation)

      checkOverloadsOverlapping(overloads)

      var requiresImplementation = true
      if (owner.containingFile is PyiFile) {
        requiresImplementation = false
      }
      else if (owner is PyClass) {
        if (owner.isProtocol(myTypeEvalContext)) {
          requiresImplementation = false
        }
        else {
          if (PyClassImpl.canHaveAbstractMethods(owner, myTypeEvalContext)) {
            if (overloads.all { PyKnownDecoratorUtil.hasAbstractDecorator(it, myTypeEvalContext) }) {
              requiresImplementation = false
            }
          }
        }
      }

      if (requiresImplementation && implementation !== functions.last()) {
        val problemElement = if (implementation == null) functions.first() else functions.last()
        registerProblem(problemElement.nameIdentifier,
                        PyPsiBundle.message("INSP.overloads.series.overloads.should.always.be.followed.by.implementation",
                                            if (owner is PyClass) 1 else 0))
      }

      if (implementation != null) {
        for (overload in overloads) {
          checkImplementationConsistency(owner, overload, implementation)
        }
      }
    }

    /**
     * Checks that [implementation] accepts all arguments that [overload] accepts: the type of each parameter of [overload]
     * must match the type of the parameter of [implementation] that takes the same argument.
     * A type variable of [overload] or of the class is rigid: [implementation] must accept each type that it can take.
     * An explicit receiver type of [overload], such as `self: Box[T]`, gives the class type parameters in [implementation] their values.
     */
    private fun checkImplementationConsistency(owner: ScopeOwner, overload: PyFunction, implementation: PyFunction) {
      val overloadParameters = overload.getParameters(myTypeEvalContext)
      val implementationParameters = implementation.getParameters(myTypeEvalContext)
      val element = overload.nameIdentifier ?: return

      fun reportMismatch(explanation: () -> PyTypeMismatchExplanation?) {
        val message = PyPsiBundle.message("INSP.overloads.this.overload.signature.not.compatible.with.implementation",
                                          if (owner is PyClass) 1 else 0)
        val diff = PyTypeDiff.paramsDiffTooltip(overloadParameters, implementationParameters, HtmlChunk.text(message), myTypeEvalContext)
        registerSignatureMismatch(element, PyInspectionMessages.ProblemMessage(message, diff), explanation)
      }

      val pairs = mapParameterTypes(overloadParameters, implementationParameters)
      if (pairs == null) {
        reportMismatch {
          PyTypeChecker.explainMismatch(PyCallableParameterListTypeImpl(overloadParameters),
                                        PyCallableParameterListTypeImpl(implementationParameters), myTypeEvalContext, element)
        }
        return
      }

      val rigidTypeVars = pairs.flatMapTo(LinkedHashSet()) { pair ->
        pair.overloadType.collectGenerics(myTypeEvalContext).typeVars +
        pair.implementationType.collectGenerics(myTypeEvalContext).typeVars.filter { it.scopeOwner != implementation }
      }
      fun firstMismatch(pairs: List<ParameterPair>, substitutions: PyTypeChecker.GenericSubstitutions): Int =
        pairs.indexOfFirst { pair ->
          !PyTypeChecker.match(pair.implementationType, pair.overloadType, myTypeEvalContext, substitutions)
        }

      val mismatch = firstMismatch(pairs, PyTypeChecker.rigidSubstitutions(rigidTypeVars))
      if (mismatch < 0) return

      reportMismatch {
        // The failed match changed its substitutions, so the explanation starts again from the pairs before the mismatch.
        val substitutions = PyTypeChecker.rigidSubstitutions(rigidTypeVars)
        firstMismatch(pairs.subList(0, mismatch), substitutions)
        val pair = pairs[mismatch]
        PyTypeChecker.explainParameterMismatch(pair.name, pair.oneBasedIndex, pair.implementationType, pair.overloadType,
                                               myTypeEvalContext, element, substitutions)
      }
    }

    /**
     * The type of a parameter of an overload and the type of the parameter of the implementation that takes the same argument.
     * [name] and [oneBasedIndex] identify the parameter in a breakdown. A receiver has no [oneBasedIndex].
     */
    private class ParameterPair(val name: String?, val oneBasedIndex: Int?, val overloadType: PyType?, val implementationType: PyType?)

    /**
     * Pairs the parameters of an overload with the parameters of the implementation that take the same arguments,
     * or returns null when the implementation cannot take all arguments of the overload.
     * The receivers make the first pair.
     */
    private fun mapParameterTypes(
      overloadParameters: List<PyCallableParameter>,
      implementationParameters: List<PyCallableParameter>,
    ): List<ParameterPair>? {
      val overloadReceiver = overloadParameters.firstOrNull()?.takeIf { it.isSelf }
      val implementationReceiver = implementationParameters.firstOrNull()?.takeIf { it.isSelf }
      if (overloadReceiver == null || implementationReceiver == null) {
        return mapArgumentTypes(overloadParameters, implementationParameters)
      }
      val overloadReceiverType = overloadReceiver.getType(myTypeEvalContext)
      val classSubstitutions = (overloadReceiverType as? PyClassType)
        ?.takeIf { it !is PySelfType }
        ?.let { PyTypeChecker.collectTypeSubstitutions(it.toInstance(), myTypeEvalContext) }
      val receiverPair = ParameterPair(implementationReceiver.name ?: overloadReceiver.name, null,
                                       receiverType(overloadReceiverType),
                                       receiverType(implementationReceiver.getType(myTypeEvalContext)))
      val pairs = listOf(receiverPair) + (mapArgumentTypes(overloadParameters.drop(1), implementationParameters.drop(1)) ?: return null)
      if (classSubstitutions == null) return pairs
      return pairs.map { pair ->
        ParameterPair(pair.name, pair.oneBasedIndex, pair.overloadType,
                      PyTypeChecker.substitute(pair.implementationType, classSubstitutions, myTypeEvalContext))
      }
    }

    /**
     * Maps the parameters with [PyCallableParameterMapping]. The mapping gives the names only for plain parameters, so with
     * `*args`, `**kwargs` or a variadic type each pair has no name.
     */
    private fun mapArgumentTypes(
      overloadParameters: List<PyCallableParameter>,
      implementationParameters: List<PyCallableParameter>,
    ): List<ParameterPair>? {
      val names = mutableListOf<String?>()
      val mappedTypes = PyCallableParameterMapping.mapCallableParameters(overloadParameters, implementationParameters,
                                                                         myTypeEvalContext, null, names)
                          ?.mappedTypes ?: return null
      val alignedNames = names.takeIf { it.size == mappedTypes.size }
      return mappedTypes.mapIndexed { index, types ->
        ParameterPair(alignedNames?.get(index), index + 1, types.first, types.second)
      }
    }

    /** A receiver without an annotation has the type `Self`, but it accepts each instance of its class, or each class object for `cls`. */
    private fun receiverType(type: PyType?): PyType? = if (type is PySelfType) type.scopeClassType else type

    /**
     * Registers an overload-incompatibility problem: the aligned parameter diff ([message]'s tooltip) with the
     * breakdown ([explanation]) appended below it as a separate on-the-fly HTML tooltip, while
     * keeping the one-line description flat.
     */
    private fun registerSignatureMismatch(element: PsiElement,
                                          message: PyInspectionMessages.ProblemMessage,
                                          explanation: () -> PyTypeMismatchExplanation?) {
      registerProblemWithTooltip(element, message, ProblemHighlightType.GENERIC_ERROR_OR_WARNING) {
        explanation()?.let { PyTypeCheckerInspectionProblemRegistrar.breakdownTooltip(message, it) }
      }
    }

    private fun checkClassMethodAndStaticMethodConsistency(overloads: List<PyFunction>, implementation: PyFunction?) {
      val modifiers = overloads.mapNotNullTo(EnumSet.noneOf(PyAstFunction.Modifier::class.java)) { it.modifier }
      for (function in overloads.asSequence() + sequenceOfNotNull(implementation)) {
        val modifier = function.modifier
        if (modifiers.contains(PyAstFunction.Modifier.CLASSMETHOD) && modifier != PyAstFunction.Modifier.CLASSMETHOD) {
          registerProblem(function.nameIdentifier, PyPsiBundle.message("INSP.overloads.use.classmethod.inconsistently"))
        }
        if (modifiers.contains(PyAstFunction.Modifier.STATICMETHOD) && modifier != PyAstFunction.Modifier.STATICMETHOD) {
          registerProblem(function.nameIdentifier, PyPsiBundle.message("INSP.overloads.use.staticmethod.inconsistently"))
        }
      }
    }

    private fun checkOverrideAndFinal(overloads: List<PyFunction>, implementation: PyFunction?) {
      if (implementation == null) {
        for (overload in overloads.tail()) {
          if (isOverride(overload)) {
            registerProblem(overload.nameIdentifier,
                            PyPsiBundle.message("INSP.overloads.override.should.be.placed.only.on.the.first.overload"))
          }
          if (PyTypingTypeProvider.isFinal(overload, myTypeEvalContext)) {
            registerProblem(overload.nameIdentifier,
                            PyPsiBundle.message("INSP.overloads.final.should.be.placed.only.on.the.first.overload"))
          }
        }
      }
      else {
        for (overload in overloads) {
          if (isOverride(overload)) {
            registerProblem(overload.nameIdentifier,
                            PyPsiBundle.message("INSP.overloads.override.should.be.placed.on.the.implementation"))
          }
          if (PyTypingTypeProvider.isFinal(overload, myTypeEvalContext)) {
            registerProblem(overload.nameIdentifier,
                            PyPsiBundle.message("INSP.overloads.final.should.be.placed.on.the.implementation"))
          }
        }
      }
    }

    private fun isOverride(function: PyFunction): Boolean {
      val decoratorList = function.decoratorList ?: return false
      return decoratorList.decorators.any { decorator ->
        PyKnownDecoratorUtil.knownDecoratorsOf(decorator, myTypeEvalContext)
          .containsAny(PyKnownDecorator.TYPING_OVERRIDE, PyKnownDecorator.TYPING_EXTENSIONS_OVERRIDE)
      }
    }

    private fun checkOverloadsOverlapping(overloads: List<PyFunction>) {
      // This analysis is N^2 so limited to a reasonable number of overloads to prevent performance issues
      if (overloads.size !in 2..OVERLOADS_ANALYSIS_LIMIT) return

      // __get__ method should be special-cased
      if (overloads.firstOrNull()?.name == PyNames.DUNDER_GET) return

      for (i in overloads.indices) {
        val current = overloads[i]
        val currCallableType = myTypeEvalContext.getType(current) as? PyCallableType ?: continue
        val currParams = currCallableType.getParameters(myTypeEvalContext) ?: continue
        val currReturnType = currCallableType.getReturnType(myTypeEvalContext)
        val currInputSignature = PyCallableParameterListTypeImpl(currParams)

        for (j in (i + 1) until overloads.size) {
          val next = overloads[j]
          val nextCallableType = myTypeEvalContext.getType(next) as? PyCallableType ?: continue
          val nextParams = nextCallableType.getParameters(myTypeEvalContext) ?: continue
          val nextReturnType = nextCallableType.getReturnType(myTypeEvalContext)

          val nextOverloadInputSignature = PyCallableParameterListTypeImpl(nextParams)

          if (PyTypeChecker.match(nextOverloadInputSignature, currInputSignature, myTypeEvalContext)) {
            val signatureRepresentation = PythonDocumentationProvider.getTypeName(nextCallableType, myTypeEvalContext)
            val message =
              buildMessage(PyPsiBundle.message("INSP.overloads.overload.overlapped.by.a.broader.type", i + 1),
                           signatureRepresentation)
            registerProblem(next.nameIdentifier, message)
          }
          else if (PyTypeChecker.match(currInputSignature, nextOverloadInputSignature, myTypeEvalContext)) {
            if (!PyTypeChecker.match(nextReturnType, currReturnType, myTypeEvalContext)) {
              val signatureRepresentation = PythonDocumentationProvider.getTypeName(currCallableType, myTypeEvalContext)
              val headline = PyPsiBundle.message("INSP.overloads.overload.overlaps.with.incompatible.return.type", j + 1)
              val message = buildMessage(headline, signatureRepresentation)
              val diff = PyTypeDiff.diffTooltip(nextCallableType, currCallableType, HtmlChunk.text(headline), myTypeEvalContext)
              if (diff != null) registerProblem(current.nameIdentifier, PyInspectionMessages.ProblemMessage(message, diff))
              else registerProblem(current.nameIdentifier, message)
            }
          }
        }
      }
    }

    @InspectionMessage
    private fun buildMessage(
      @Nls msg: String,
      @NlsSafe signature: String,
    ): String = XmlStringUtil
      .wrapInHtml(buildHtmlChunk {
        append(msg)
        append(HtmlChunk.br())
        append(PyPsiBundle.message("INSP.overloads.overload.conflicting.signature", signature))
      }.toString())
  }

  private class GroupingFunctionsByNameProcessor : Processor<PyFunction> {

    val result: MutableMap<String, MutableList<PyFunction>> = HashMap()

    override fun process(t: PyFunction?): Boolean {
      val name = t?.name
      if (name != null) {
        result
          .getOrPut(name) { SortedList { f1, f2 -> f1.textOffset - f2.textOffset } }
          .add(t)
      }

      return true
    }
  }
}
