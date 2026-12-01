// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.google.common.collect.ImmutableMap
import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PyStringFormatParser
import com.jetbrains.python.PyStringFormatParser.NewStyleSubstitutionChunk
import com.jetbrains.python.PyStringFormatParser.PercentSubstitutionChunk
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.codeInsight.PySubstitutionChunkReference
import com.jetbrains.python.codeInsight.fstrings.PyFormatSpec
import com.jetbrains.python.codeInsight.fstrings.PyFormatSpecComponent
import com.jetbrains.python.codeInsight.fstrings.PyFormatSpecComponentKind
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.inspections.PyInspectionMessages.ProblemMessage
import com.jetbrains.python.inspections.quickfix.PyAddDunderMethodQuickFix
import com.jetbrains.python.inspections.quickfix.PyAddSpecifierToFormatQuickFix
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyComprehensionElement
import com.jetbrains.python.psi.PyConditionalExpression
import com.jetbrains.python.psi.PyDictLiteralExpression
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFStringFragment
import com.jetbrains.python.psi.PyFStringFragmentFormatPart
import com.jetbrains.python.psi.PyFormattedStringElement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyLiteralExpression
import com.jetbrains.python.psi.PyNumericLiteralExpression
import com.jetbrains.python.psi.PyParenthesizedExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySequenceExpression
import com.jetbrains.python.psi.PySliceItem
import com.jetbrains.python.psi.PyStringDunderUtil.KNOWN_COMPLEX_TYPES
import com.jetbrains.python.psi.PyStringDunderUtil.KNOWN_DECIMAL_TYPES
import com.jetbrains.python.psi.PyStringDunderUtil.KNOWN_FORMAT_MINI_LANGUAGE_TYPES
import com.jetbrains.python.psi.PyStringDunderUtil.KNOWN_INT_TYPES
import com.jetbrains.python.psi.PyStringDunderUtil.isAllowedFormatOverride
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyStringLiteralDecoder
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyABCUtil
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.PyCallableArgument
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyLegacyDocstringTypeParser
import com.jetbrains.python.psi.types.PyLiteralType
import com.jetbrains.python.psi.types.PyTupleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker.match
import com.jetbrains.python.psi.types.PyTypeUtil.asUnionSequence
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.isAnyOrUnknown
import com.jetbrains.python.psi.types.isNoneType
import com.jetbrains.python.pyi.PyiUtil
import org.jetbrains.annotations.ApiStatus
import java.math.BigInteger
import java.util.function.ToIntFunction
import java.util.stream.Collectors
import kotlin.math.max

@ApiStatus.Internal
class PyStringFormatInspection : PyInspection() {
  override fun buildVisitor(
    holder: ProblemsHolder,
    isOnTheFly: Boolean,
    session: LocalInspectionToolSession,
  ): PsiElementVisitor = Visitor(holder, PyInspectionVisitor.getContext(session))

  class Visitor(holder: ProblemsHolder, context: TypeEvalContext) : PyInspectionVisitor(holder, context) {
    private class Inspection(private val myVisitor: Visitor, private val myTypeEvalContext: TypeEvalContext) {
      private val myUsedMappingKeys: MutableMap<String, Boolean> = HashMap()
      private var myExpectedArguments = 0
      var isProblem: Boolean = false
        private set

      private val myFormatSpec: MutableMap<String?, String> = LinkedHashMap()

      // return number of arguments or null if it can not be computed
      fun inspectArguments(rightExpression: PyExpression?, problemTarget: PsiElement): Int? {
        val SIMPLE_RHS_EXPRESSIONS = arrayOf(
          PyLiteralExpression::class.java,
          PySubscriptionExpression::class.java,
          PyBinaryExpression::class.java,
          PyConditionalExpression::class.java
        )
        val builtinCache = PyBuiltinCache.getInstance(problemTarget)
        val resolveContext = PyResolveContext.defaultContext(myTypeEvalContext)

        val s = myFormatSpec["1"]
        if (rightExpression is PySubscriptionExpression &&
            rightExpression.indexExpression is PySliceItem && s != null
        ) {
          val sliceItem = rightExpression.indexExpression as PySliceItem
          val type = myTypeEvalContext.getType(rightExpression.operand) ?: return null
          val stringType = PyBuiltinCache.getInstance(rightExpression).getStringType(LanguageLevel.forElement(rightExpression))
          val listType: PyType? = PyBuiltinCache.getInstance(rightExpression).listType

          if (match(listType, type, myTypeEvalContext)
              || match(stringType, type, myTypeEvalContext)
          ) {
            checkTypeCompatible(
              problemTarget, builtinCache.strType,
              PyLegacyDocstringTypeParser.getTypeByName(problemTarget, s, myTypeEvalContext)
            )
            return 1
          }
          val lower: PyExpression? = sliceItem.lowerBound
          val upper: PyExpression? = sliceItem.upperBound
          val stride: PyExpression? = sliceItem.stride
          if (upper is PyNumericLiteralExpression) {
            val lowerVal: BigInteger?
            if (lower is PyNumericLiteralExpression) {
              lowerVal = lower.bigIntegerValue
            }
            else {
              lowerVal = BigInteger.ZERO
            }
            val count = (upper.bigIntegerValue.subtract(lowerVal)).toInt()
            val strideVal = if (stride is PyNumericLiteralExpression) {
              stride.bigIntegerValue.toInt()
            }
            else 1
            val res = count / strideVal
            val residue = if (count % strideVal == 0) 0 else 1
            return res + residue
          }
          return null
        }
        else if (PsiTreeUtil.instanceOf(rightExpression, *SIMPLE_RHS_EXPRESSIONS)) {
          if (s != null) {
            val rightType = myTypeEvalContext.getType(rightExpression!!)
            for (member in rightType.asUnionSequence()) {
              if (member is PyTupleType) {
                matchEntireTupleTypes(problemTarget, member)
                return member.elementCount
              }
              else {
                checkExpressionType(rightExpression, s, problemTarget)
              }
            }
          }
          return 1
        }
        else if (rightExpression is PyReferenceExpression) {
          if (PyNames.DUNDER_DICT == rightExpression.name) return null

          val resolveResults =
            rightExpression.multiFollowAssignmentsChain(resolveContext)
          if (resolveResults.isEmpty()) {
            return null
          }

          val pyElement = PyUtil.filterTopPriorityResults(resolveResults)[0].element
          if (pyElement === rightExpression || pyElement !is PyExpression) {
            return null
          }
          if (pyElement is PyDictLiteralExpression) {
            return inspectDict(rightExpression, problemTarget, true)
          }
          return inspectArguments(pyElement, problemTarget)
        }
        else if (rightExpression is PyCallExpression) {
          val callee = rightExpression.callee
          if (callee != null && "dict" == callee.name) return 1
          return inspectCallExpression(rightExpression, resolveContext, myTypeEvalContext).takeIf { it >= 0 }
        }
        else if (rightExpression is PyParenthesizedExpression) {
          val rhs = rightExpression.containedExpression
          if (rhs != null) {
            return inspectArguments(rhs, problemTarget)
          }
        }
        else if (rightExpression is PyTupleExpression) {
          if (PsiTreeUtil.isAncestor(problemTarget, rightExpression, false)) {
            val expressions = rightExpression.elements
            var i = 1
            for (expression in expressions) {
              val formatSpec = myFormatSpec[i.toString()]
              if (formatSpec != null) {
                checkExpressionType(expression, formatSpec, expression)
              }
              ++i
            }
            return expressions.size
          }
          else {
            val tupleType = myTypeEvalContext.getType(rightExpression) as? PyTupleType ?: return null
            matchEntireTupleTypes(problemTarget, tupleType)
            return tupleType.elementCount
          }
        }
        else if (rightExpression is PyDictLiteralExpression) {
          return inspectDict(rightExpression, problemTarget, false)
        }
        else if (PsiTreeUtil.instanceOf(rightExpression, PySequenceExpression::class.java, PyComprehensionElement::class.java)) {
          if (s != null) {
            checkTypeCompatible(
              problemTarget, builtinCache.strType,
              PyLegacyDocstringTypeParser.getTypeByName(problemTarget, s, myTypeEvalContext)
            )
            return 1
          }
        }
        return null
      }

      fun matchEntireTupleTypes(rightExpression: PsiElement, rightExpressionType: PyTupleType?) {
        val expectedElementTypes = myFormatSpec.values.map { name ->
          val builtinCache = PyBuiltinCache.getInstance(rightExpression)
          val expected = PyLegacyDocstringTypeParser.getTypeByName(rightExpression, name, myTypeEvalContext)
          if (expected === builtinCache.strType) PyAnyType.unknown
          else expected
        }
        val expectedTupleType = PyTupleType.create(rightExpression, expectedElementTypes)
        checkTypeCompatible(rightExpression, rightExpressionType, expectedTupleType)
      }

      // inspects dict expressions. Finds key-value pairs from subscriptions if addSubscriptions is true.
      fun inspectDict(rightExpression: PyExpression, problemTarget: PsiElement, addSubscriptions: Boolean): Int {
        val additionalExpressions: Map<PyExpression, PyExpression>
        val pyElement = if (addSubscriptions) {
          additionalExpressions = addSubscriptions(
            rightExpression.containingFile,
            rightExpression.text
          )
          val resolveContext = PyResolveContext.defaultContext(myTypeEvalContext)
          (rightExpression as PyReferenceExpression).followAssignmentsChain(resolveContext).element
        }
        else {
          additionalExpressions = HashMap()
          rightExpression
        }
        if (pyElement == null) return 0
        val expressions = (pyElement as PyDictLiteralExpression).elements
        if (myUsedMappingKeys.isEmpty()) {
          if (myExpectedArguments > 0) {
            if (myExpectedArguments > 1 && myExpectedArguments == (expressions.size + additionalExpressions.size)) {
              // probably "%s %s" % {'a':1, 'b':2}, with names forgotten in template
              registerProblem(rightExpression, PyPsiBundle.message("INSP.format.requires.no.mapping"))
            }
            else {
              // "braces: %s" % {'foo':1} gives "braces: {'foo':1}", implicit str() kicks in
              return 1
            }
          }
          else {
            // "foo" % {whatever} is just "foo"
            return 0
          }
        }
        var referenceKeyNumber = 0
        for (expression in expressions) {
          val key = expression.key
          val value = expression.value
          when (key) {
            is PyStringLiteralExpression -> resolveMappingKey(problemTarget, key, value)
            is PyReferenceExpression -> referenceKeyNumber++
          }
        }
        for (expression in additionalExpressions.entries) {
          val key = expression.key
          val value = expression.value
          when (key) {
            is PyStringLiteralExpression -> resolveMappingKey(problemTarget, key, value)
            is PyReferenceExpression -> referenceKeyNumber++
          }
        }

        var unresolved = 0
        for (key in myUsedMappingKeys.keys) {
          if (!myUsedMappingKeys[key]!!) {
            unresolved++
            if (unresolved > referenceKeyNumber) {
              registerProblem(problemTarget, PyPsiBundle.problemMessage("INSP.str.format.key.has.no.argument", key))
              break
            }
          }
        }
        return expressions.size + additionalExpressions.size
      }

      fun resolveMappingKey(problemTarget: PsiElement, key: PyStringLiteralExpression, value: PyExpression?) {
        val name = key.stringValue
        if (myUsedMappingKeys[name] != null) {
          myUsedMappingKeys[name] = true
          if (value != null) {
            checkExpressionType(value, myFormatSpec[name]!!, problemTarget)
          }
        }
      }

      fun registerProblem(
        problemTarget: PsiElement,
        @InspectionMessage message: @InspectionMessage String,
        quickFix: LocalQuickFix,
      ) {
        isProblem = true
        myVisitor.registerProblem(problemTarget, message, quickFix)
      }

      fun registerProblem(problemTarget: PsiElement, @InspectionMessage message: @InspectionMessage String) {
        isProblem = true
        myVisitor.registerProblem(problemTarget, message)
      }

      fun registerProblem(problemTarget: PsiElement, message: ProblemMessage) {
        isProblem = true
        myVisitor.registerProblem(problemTarget, message)
      }

      fun checkExpressionType(
        expression: PyExpression,
        expectedTypeName: String,
        problemTarget: PsiElement,
      ) {
        val actual = myTypeEvalContext.getType(expression)
        val expected = PyLegacyDocstringTypeParser.getTypeByName(problemTarget, expectedTypeName, myTypeEvalContext)
        if (actual != null) {
          checkTypeCompatible(problemTarget, actual, expected)
        }
      }

      fun checkTypeCompatible(
        problemTarget: PsiElement,
        actual: PyType?,
        expected: PyType?,
      ) {
        if (expected != null && PyNames.TYPE_STR == expected.name) {
          return
        }
        if (actual != null && !match(expected, actual, myTypeEvalContext)) {
          registerProblem(problemTarget, PyPsiBundle.message("INSP.str.format.unexpected.argument.type", actual.name))
        }
      }

      fun inspectPercentFormat(formatExpression: PyStringLiteralExpression) {
        val value = formatExpression.text
        val chunks = PyStringFormatParser.filterSubstitutions(PyStringFormatParser.parsePercentFormat(value))

        myExpectedArguments = chunks.size
        myUsedMappingKeys.clear()

        // if use mapping keys
        val mapping = !chunks.isEmpty() && chunks[0]!!.mappingKey != null
        for (i in chunks.indices) {
          val chunk = chunks[i] as? PercentSubstitutionChunk
          if (chunk != null) {
            // Mapping key
            var mappingKey: String? = (i + 1).toString()
            if (mapping) {
              if (chunk.mappingKey == null || chunk.isUnclosedMapping) {
                registerProblem(formatExpression, PyPsiBundle.message("INSP.too.few.keys"))
                break
              }
              mappingKey = chunk.mappingKey
              myUsedMappingKeys[mappingKey!!] = false
            }

            // Minimum field width
            inspectWidth(formatExpression, chunk.width)

            // Precision
            inspectWidth(formatExpression, chunk.precision)

            // Format specifier
            val conversionType = chunk.conversionType
            if (conversionType == 'b') {
              val languageLevel = LanguageLevel.forElement(formatExpression)
              if (languageLevel.isOlderThan(LanguageLevel.PYTHON35) || !isBytesLiteral(formatExpression, myTypeEvalContext)) {
                registerProblem(formatExpression, PyPsiBundle.message("INSP.str.format.unsupported.format.character.b"))
                return
              }
            }
            val languageLevel = LanguageLevel.forElement(formatExpression)
            if (conversionType in PERCENT_FORMAT_CONVERSIONS && !(languageLevel.isPython2 && conversionType == 'a')) {
              myFormatSpec[mappingKey] = PERCENT_FORMAT_CONVERSIONS[conversionType]!!
              continue
            }
            registerProblem(
              formatExpression,
              PyPsiBundle.message("INSP.no.format.specifier.char"),
              PyAddSpecifierToFormatQuickFix()
            )
            return
          }
        }
      }


      fun inspectWidth(formatExpression: PyStringLiteralExpression, width: String?) {
        if ("*" != width) return
        ++myExpectedArguments
        if (!myUsedMappingKeys.isEmpty()) {
          registerProblem(
            formatExpression,
            PyPsiBundle.message("INSP.str.format.can.not.use.star.in.formats.when.using.mapping")
          )
        }
      }

      fun inspectValues(rightExpression: PyExpression?) {
        if (rightExpression == null) return
        if (rightExpression is PyParenthesizedExpression) {
          inspectValues(rightExpression.containedExpression)
        }
        else {
          val type = myTypeEvalContext.getType(rightExpression)
          if (type is PyClassType) {
            if (myUsedMappingKeys.isNotEmpty() && !PyABCUtil.isSubclass(type.pyClass, PyNames.MAPPING, myTypeEvalContext)) {
              registerProblem(rightExpression, PyPsiBundle.message("INSP.format.requires.mapping"))
              return
            }
          }
          inspectArgumentsNumber(rightExpression)
        }
      }

      fun inspectArgumentsNumber(rightExpression: PyExpression) {
        val arguments = inspectArguments(rightExpression, rightExpression)
        if (myUsedMappingKeys.isEmpty() && arguments != null) {
          if (myExpectedArguments < arguments) {
            registerProblem(rightExpression, PyPsiBundle.message("INSP.too.many.args.for.fmt.string"))
          }
          else if (myExpectedArguments > arguments) {
            registerProblem(rightExpression, PyPsiBundle.message("INSP.too.few.args.for.fmt.string"))
          }
        }
      }

      companion object {
        private val PERCENT_FORMAT_CONVERSIONS = ImmutableMap.builder<Char, String>()
          .put('d', "int or long or float")
          .put('i', "int or long or float")
          .put('o', "int or long or float")
          .put('u', "int or long or float")
          .put('x', "int or long or float")
          .put('X', "int or long or float")
          .put('e', "float")
          .put('E', "float")
          .put('f', "float")
          .put('F', "float")
          .put('g', "float")
          .put('G', "float")
          .put('c', "str")
          .put('r', "str")
          .put('a', "str")
          .put('s', "str")
          .put('b', "bytes")
          .build()

        private fun addSubscriptions(file: PsiFile?, operand: String?): Map<PyExpression, PyExpression> {
          val additionalExpressions: MutableMap<PyExpression, PyExpression> = HashMap()
          val subscriptionExpressions =
            PsiTreeUtil.findChildrenOfType(file, PySubscriptionExpression::class.java)
          for (expr in subscriptionExpressions) {
            if (expr.operand.text == operand) {
              val parent = expr.parent
              if (parent is PyAssignmentStatement) {
                if (expr == parent.leftHandSideExpression) {
                  val key = expr.indexExpression
                  if (key != null) {
                    additionalExpressions[key] = parent.assignedValue!!
                  }
                }
              }
            }
          }
          return additionalExpressions
        }

        private fun isBytesLiteral(expr: PyStringLiteralExpression, context: TypeEvalContext): Boolean {
          val builtinCache = PyBuiltinCache.getInstance(expr)
          val bytesType = builtinCache.getBytesType(LanguageLevel.forElement(expr))
          val actualType = context.getType(expr)
          return bytesType != null && actualType != null && match(bytesType, actualType, context)
        }
      }
    }

    private class NewStyleInspection(
      private val myText: String,
      private val myProblemTarget: PyElement,
      private val myVisitor: Visitor,
      private val myTypeEvalContext: TypeEvalContext,
    ) {
      constructor(
        myFormatExpression: PyStringLiteralExpression,
        myVisitor: Visitor,
        myTypeEvalContext: TypeEvalContext,
      ) : this(myFormatExpression.text, myFormatExpression, myVisitor, myTypeEvalContext)

      constructor(
        myFormatExpression: PyFStringFragmentFormatPart,
        myVisitor: Visitor,
        myTypeEvalContext: TypeEvalContext,
      ) : this(myFormatExpression.text, myFormatExpression, myVisitor, myTypeEvalContext)

      var isProblem: Boolean = false
        private set

      private val myFormatSpec = mutableMapOf<String, Set<String>>()

      fun inspect() {
        val parser = PyStringFormatParser(myText)
        val chunks = parser.parseNewStyle().filterIsInstance<NewStyleSubstitutionChunk>()
        for ((i, chunk) in chunks.withIndex()) {
          val prevChunk = if (i > 0) chunks[i - 1] else null

          if (prevChunk != null) {
            if (prevChunk.manualPosition != null && chunk.autoPosition != null) {
              registerProblem(myProblemTarget, PyPsiBundle.message("INSP.manual.to.auto.field.numbering"))
            }
            else if (prevChunk.autoPosition != null && chunk.manualPosition != null) {
              registerProblem(myProblemTarget, PyPsiBundle.message("INSP.auto.to.manual.field.numbering"))
            }
          }
          val mappingKey = inspectNewStyleChunkAndGetMappingKey(chunk)
          val anchor = myProblemTarget as? PyStringLiteralExpression
          if (!isProblem && anchor != null) {
            inspectArguments(chunk, mappingKey, anchor)
          }
        }
      }

      fun inspectNewStyleChunkAndGetMappingKey(chunk: NewStyleSubstitutionChunk): String {
        val supportedTypes = HashSet<String>()
        var hasTypeOptions = false

        val mappingKey = chunk.mappingKey ?: chunk.position.toString()

        // inspect options available only for numeric types
        if (chunk.hasSignOption() || chunk.useAlternateForm() || chunk.hasZeroPadding() || chunk.hasThousandsSeparator()) {
          specifyTypes(supportedTypes, NUMERIC_BUILTIN_TYPES)
          hasTypeOptions = true
        }

        if (chunk.precision != null) {
          // TODO: actually availableTypes doesn't reject int, because int is compatible with float and complex, need to check QName
          specifyTypes(supportedTypes, setOf(PyNames.TYPE_STR, PyNames.TYPE_FLOAT, PyNames.TYPE_COMPLEX))
          hasTypeOptions = true
        }

        val conversionType = chunk.conversionType
        if (conversionType != Character.MIN_VALUE) {
          NEW_STYLE_FORMAT_CONVERSIONS[conversionType]?.let {
            specifyTypes(supportedTypes, it)
            hasTypeOptions = true
          } ?: registerProblem(myProblemTarget, PyPsiBundle.problemMessage("INSP.unsupported.format.character", conversionType))
        }

        if (supportedTypes.isNotEmpty()) {
          myFormatSpec[mappingKey] = supportedTypes
        }
        else if (hasTypeOptions) {
          registerProblem(myProblemTarget, PyPsiBundle.message("INSP.incompatible.options", mappingKey))
        }
        return mappingKey
      }

      fun inspectArguments(chunk: NewStyleSubstitutionChunk, mappingKey: String, anchor: PyStringLiteralExpression) {
        val target = PySubstitutionChunkReference(anchor, chunk).resolve()
        val hasElementIndex = chunk.mappingKeyElementIndex != null
        if (target == null) {
          val chunkMapping = chunk.mappingKey
          if (chunkMapping != null) {
            registerProblem(
              myProblemTarget,
              if (hasElementIndex) PyPsiBundle.problemMessage("INSP.too.few.args.for.fmt.string")
              else PyPsiBundle.problemMessage(
                "INSP.str.format.key.has.no.argument",
                chunkMapping
              )
            )
          }
          else {
            registerProblem(myProblemTarget, PyPsiBundle.message("INSP.too.few.args.for.fmt.string"))
          }
        }
        else {
          checkTypesCompatibleForCheckedTypesOnly(myProblemTarget, target, mappingKey)
        }
      }

      fun registerProblem(problemTarget: PsiElement, @InspectionMessage message: @InspectionMessage String) {
        isProblem = true
        myVisitor.registerProblem(problemTarget, message)
      }

      fun registerProblem(problemTarget: PsiElement, message: ProblemMessage) {
        isProblem = true
        myVisitor.registerProblem(problemTarget, message)
      }

      fun checkTypesCompatibleForCheckedTypesOnly(
        anchor: PyElement,
        target: PsiElement,
        mappingKey: String,
      ) {
        val typedElement = target as? PyTypedElement ?: return
        val type = myFormatSpec[mappingKey]?.joinToString(" or ") ?: return
        val actual = PyUnionType.toNonWeakType(myTypeEvalContext.getType(typedElement)) ?: return
        val expected = PyLegacyDocstringTypeParser.getTypeByName(anchor, type) ?: return
        if (
          actual.asUnionSequence().all { (it as? PyClassType)?.classQName in KNOWN_FORMAT_MINI_LANGUAGE_TYPES }
          && !match(expected, actual, myTypeEvalContext)
        ) {
          registerProblem(typedElement, PyPsiBundle.message("INSP.str.format.unexpected.argument.type", actual.name))
        }
      }

      companion object {

        private fun specifyTypes(types: MutableSet<String>, supportedTypes: Set<String>) {
          if (types.isEmpty()) {
            types.addAll(supportedTypes)
          }
          else {
            types.retainAll(supportedTypes)
          }
        }
      }
    }

    override fun visitPyBinaryExpression(node: PyBinaryExpression) {
      if (node.leftExpression is PyStringLiteralExpression && node.isOperator("%")) {
        val inspection = Inspection(this, myTypeEvalContext)
        inspection.inspectPercentFormat(node.leftExpression as PyStringLiteralExpression)
        if (inspection.isProblem) {
          return
        }
        inspection.inspectValues(node.rightExpression)
      }
    }

    override fun visitPyCallExpression(node: PyCallExpression) {
      val callee = node.callee
      if (callee != null && callee.name != null && callee.name == PyNames.FORMAT) {
        val literalExpression =
          PsiTreeUtil.getChildOfType(callee, PyStringLiteralExpression::class.java)
        if (literalExpression != null) {
          val inspection = NewStyleInspection(literalExpression, this, myTypeEvalContext)
          inspection.inspect()
        }
      }
    }

    override fun visitPyFStringFragment(node: PyFStringFragment) {
      val formatPart = node.formatPart ?: return
      val expression = node.expression ?: return
      // A t-string gives the format spec of its field to its processor and does not call `format()`.
      // A field nested in that spec is formatted at once, so it is checked.
      if ((node.parent as? PyFormattedStringElement)?.isTemplate == true) return

      val formatSpecText = formatPart.text
      if (formatSpecText.isEmpty()) return
      val actualType = expression.getType(myTypeEvalContext)

      if (node.typeConversion == null) {
        val hasObjectFormat = actualType.asUnionSequence().firstOrNull {
          if (it.isAnyOrUnknown || it.hasWellKnownFormatMethod(expression, myTypeEvalContext)) false
          else (it as? PyClassType)?.pyClass?.let { pyClass ->
            // Type stubs (.pyi) frequently omit __str__, __repr__, and __format__ even when the runtime
            // .py module defines them, so fall back to the implementation class to avoid false positives.
            val implementation = PyiUtil.getOriginalElementOrLeaveAsIs(pyClass, PyClass::class.java)
            val implementationMethod = implementation.findMethodInImplementations(PyNames.DUNDER_FORMAT, myTypeEvalContext)
                                       ?: return@firstOrNull true
            implementationMethod.qualifiedName == "${PyNames.FQN.OBJECT}.${PyNames.DUNDER_FORMAT}"
          } ?: true
        }
        if (hasObjectFormat != null) {
          if (hasObjectFormat is PyClassType) {
            registerProblem(formatPart, PyPsiBundle.problemMessage("INSP.str.format.default.object.format", PyInspectionMessages.CodifiedParam.ofType(actualType, formatPart, myTypeEvalContext)),
                            ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
                            PyAddDunderMethodQuickFix(hasObjectFormat.pyClass, PyNames.DUNDER_FORMAT))
          }
          else registerProblem(formatPart, PyPsiBundle.problemMessage("INSP.str.format.default.object.format", PyInspectionMessages.CodifiedParam.ofType(actualType, formatPart, myTypeEvalContext)))
          return
        }
      }

      // A type conversion gives a `str`, whatever the type of the expression is.
      val usesStandardGrammar = { type: PyType? ->
        node.typeConversion != null || type.hasWellKnownFormatMethod(expression, myTypeEvalContext)
      }
      if (!actualType.asUnionSequence().any(usesStandardGrammar)) return

      val inspection = NewStyleInspection(formatPart, this, myTypeEvalContext)
      inspection.inspect()

      // If the format spec embeds nested expressions like `{width}`, we cannot statically know
      // what its final form looks like; skip the type-char and "invalid spec" checks.
      if (PsiTreeUtil.findChildOfType(formatPart, PyFStringFragment::class.java) != null) return

      val decodedSpec = decodeFormatSpec(formatPart) ?: return
      // A member with its own `__format__` can accept any spec, so a grammar error needs all members.
      val allMembersUseStandardGrammar = actualType.asUnionSequence().all(usesStandardGrammar)
      val components = PyFormatSpec.parseStrict(decodedSpec.text)
      if (components == null) {
        if (allMembersUseStandardGrammar) {
          val specRange = TextRange(if (formatSpecText.startsWith(':')) 1 else 0, formatSpecText.length)
          val message = PyPsiBundle.problemMessage("INSP.str.format.invalid.format.spec", specRange.substring(formatSpecText))
          registerProblem(formatPart, message, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, rangeInElement = specRange)
        }
        return
      }

      val type = components.firstOrNull { it.kind == PyFormatSpecComponentKind.TYPE }
      val typeChar = type?.text?.singleOrNull()
      if (type != null) {
        val typeRange = decodedSpec.sourceRange(type)
        if (typeChar == null || typeChar !in NEW_STYLE_FORMAT_CONVERSIONS) {
          if (allMembersUseStandardGrammar) {
            val message = PyPsiBundle.problemMessage("INSP.str.format.invalid.format.spec", type.text)
            registerProblem(formatPart, message, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, rangeInElement = typeRange)
          }
          return
        }
        if (checkFStringComponentType(node, expression, formatPart, typeChar, typeRange, allowedFormatOverrideQNames(typeChar))) return
      }

      // The options that are valid for numeric values only (sign, alternate form, thousands separator). The grouping
      // of the fractional part is valid for `str` since Python 3.14.
      val numericOnlyOption = components
        .takeWhile { it.kind != PyFormatSpecComponentKind.PRECISION_MARK }
        .firstOrNull { it.kind in NUMERIC_ONLY_OPTION_KINDS || it.kind == PyFormatSpecComponentKind.GROUPING && it.text == "," }
      if (numericOnlyOption != null &&
          checkFStringComponentType(node, expression, formatPart, numericOnlyOption.text.single(),
                                    decodedSpec.sourceRange(numericOnlyOption), KNOWN_COMPLEX_TYPES)) {
        return
      }

      checkBuiltinFormatOptions(node, expression, formatPart, components, typeChar, decodedSpec)
    }

    /**
     * Reports an option that `format()` of the builtin `int`, `float`, `complex` or `str` rejects, although the grammar
     * and the type char allow it. For example, `int` rejects a precision, and `str` rejects the `=` alignment.
     */
    private fun checkBuiltinFormatOptions(
      node: PyFStringFragment,
      expression: PyExpression,
      formatPart: PyFStringFragmentFormatPart,
      components: List<PyFormatSpecComponent>,
      typeChar: Char?,
      decodedSpec: DecodedFormatSpec,
    ) {
      val actual = formattedValueType(node, expression) ?: return
      var violation: BuiltinFormatViolation? = null
      val violatingTypes = mutableListOf<PyType>()
      for (member in actual.asUnionSequence().filterNotNull()) {
        val formatOwner = member.builtinFormatOwner(expression, myTypeEvalContext) ?: continue
        val memberViolation = findBuiltinFormatViolation(formatOwner, components, typeChar) ?: continue
        if (violation == null) violation = memberViolation
        if (memberViolation == violation) violatingTypes.add(member)
      }
      if (violation == null) return

      val typeName by lazy {
        violatingTypes.joinToString(" | ") {
          PythonDocumentationProvider.getTypeName(PyLiteralType.upcastLiteralToClass(it), myTypeEvalContext)
        }
      }
      val message = when (violation.kind) {
        BuiltinFormatViolationKind.PRECISION -> PyPsiBundle.problemMessage("INSP.str.format.precision.not.supported", typeName)
        BuiltinFormatViolationKind.OPTION -> PyPsiBundle.problemMessage("INSP.str.format.code.not.supported", violation.text, typeName)
        BuiltinFormatViolationKind.OPTION_WITH_TYPE_CHAR ->
          PyPsiBundle.problemMessage("INSP.str.format.code.not.supported.with.type", violation.text, typeChar.toString())
      }
      val range = decodedSpec.sourceRange(violation.startOffset, violation.endOffset)
      registerProblem(formatPart, message, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, rangeInElement = range)
    }

    /** The type that `format()` gets. A type conversion gives a `str`. */
    private fun formattedValueType(node: PyFStringFragment, expression: PyExpression): PyType? =
      if (node.typeConversion != null) {
        PyLegacyDocstringTypeParser.getTypeByName(expression, PyNames.TYPE_STR, myTypeEvalContext)
      }
      else {
        PyUnionType.toNonWeakType(myTypeEvalContext.getType(expression))
      }

    /**
     * The builtin class whose `__format__` formats an instance of this type, or `null` when it is not one of [BUILTIN_FORMAT_OWNERS].
     *
     * Since Python 3.11, an enum with a mixin such as `int` gets the `__format__` of `Enum`, which formats `str(self)`.
     * Only a [REPR_ENUM] keeps the `__format__` of its mixin. The stubs do not show this, so all other enums get `null`.
     */
    private fun PyType.builtinFormatOwner(location: PyExpression, context: TypeEvalContext): String? {
      if (this !is PyClassType || isDefinition) return null
      if (pyClass.isSubclass(PyNames.FQN.ENUM, context) && !pyClass.isSubclass(REPR_ENUM, context)) return null
      return formatMethodOwners(location, context).firstOrNull()?.takeIf { it in BUILTIN_FORMAT_OWNERS }
    }

    /** The qualified names of the classes that declare the `__format__` of an instance of this type. */
    private fun PyClassType.formatMethodOwners(location: PyExpression, context: TypeEvalContext): List<String> {
      val resolveContext = PyResolveContext.defaultContext(context)
      val results = resolveMember(PyNames.DUNDER_FORMAT, location, AccessDirection.READ, resolveContext) ?: return emptyList()
      return results.mapNotNull { (it.element as? PyFunction)?.containingClass?.qualifiedName }
    }

    /**
     * Reports [expression] when its type is incompatible with a format component, mirroring the logic used for both
     * presentation type chars and numeric-only options. [allowedQNames] are the fully qualified names of types whose
     * `__format__` override is trusted to accept the component (e.g. `decimal.Decimal`, numpy scalars).
     * The problem is highlighted at [reportRange] within the format part and names [reportChar].
     * Returns true when it reports a problem.
     */
    private fun checkFStringComponentType(
      node: PyFStringFragment,
      expression: PyExpression,
      formatPart: PyFStringFragmentFormatPart,
      reportChar: Char,
      reportRange: TextRange,
      allowedQNames: Set<String>,
    ): Boolean {
      val actual = formattedValueType(node, expression) ?: return false

      val incompatibleTypes = actual.asUnionSequence()
        .filter { member ->
          member != null
          && (member.hasWellKnownFormatMethod(expression, myTypeEvalContext)
              || member.isNoneType)
          && !member.isAllowedFormatOverride(allowedQNames, myTypeEvalContext)
        }
        .toList()
      if (incompatibleTypes.isEmpty()) return false

      val incompatibleTypeName =
        incompatibleTypes.joinToString(" | ") { PythonDocumentationProvider.getTypeName(PyLiteralType.upcastLiteralToClass(it), myTypeEvalContext) }
      val message = PyPsiBundle.problemMessage("INSP.str.format.code.not.supported", reportChar, incompatibleTypeName)
      registerProblem(formatPart, message, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, rangeInElement = reportRange)
      return true
    }

    /**
     * Returns true when this type's formatting is one we model and can validate format codes against. That is the
     * case when it is a type we explicitly know (a builtin such as `str`/`int`/`float`/`complex`, or a known numeric
     * library type listed in [KNOWN_FORMAT_MINI_LANGUAGE_TYPES] such as `decimal.Decimal`, `fractions.Fraction`, numpy scalars), or when
     * it is a subclass that inherits `__format__` from one of those well-known classes (e.g. `class MyInt(int)`).
     *
     * It returns false for a type that supplies its own `__format__` not backed by a well-known class (a user class,
     * or a subclass that redefines `__format__`): we cannot statically know which format specs the override accepts,
     * so we trust it. It also returns false for a type that merely inherits `object.__format__`, which accepts only an
     * empty spec — a separate concern from format-code mismatches.
     */
    private fun PyType?.hasWellKnownFormatMethod(location: PyExpression, context: TypeEvalContext): Boolean {
      if (this == null) return false
      if (this !is PyClassType) return false
      if (pyClass.qualifiedName in KNOWN_FORMAT_MINI_LANGUAGE_TYPES) return true
      return formatMethodOwners(location, context).any { it in KNOWN_FORMAT_MINI_LANGUAGE_TYPES }
    }

    companion object {
      fun inspectCallExpression(
        callExpression: PyCallExpression,
        resolveContext: PyResolveContext,
        evalContext: TypeEvalContext,
      ): Int {
        val statistics = callExpression.multiResolveCallee(resolveContext)
          .stream()
          .map { callableType ->
            callableType.getCallType(evalContext, callExpression, callExpression.arguments.map { PyCallableArgument(it) })
          }
          .collect(
            Collectors.summarizingInt(
              ToIntFunction { callType ->
                when {
                  callType.isNoneType -> 1
                  callType is PyClassType -> {
                    callType.countElements(evalContext)
                  }
                  callType is PyUnionType -> {
                    var maxNumber = 1
                    var allForSure = true
                    for (member in callType.members) {
                      val classType = member as? PyClassType
                      if (classType != null) {
                        val elementsCount: Int = classType.countElements(evalContext)
                        allForSure = allForSure && elementsCount != -1
                        maxNumber = max(maxNumber, elementsCount)
                      }
                      else if (!member.isNoneType) {
                        allForSure = false
                      }
                    }
                    if (allForSure) maxNumber else -1
                  }
                  else -> -1
                }
              }
            )
          )

        return if (statistics.min == statistics.max) {
          statistics.min
        }
        else -1
      }

      private fun PyClassType.countElements(evalContext: TypeEvalContext) = when {
        !pyClass.isSubclass(PyNames.FQN.TUPLE, evalContext) -> 1
        this is PyTupleType -> elementCount
        else -> -1
      }
    }
  }
}

/**
 * The short names of the numeric builtins. A format option gives these names, and the options of a field intersect them by name.
 * `PyLegacyDocstringTypeParser.getTypeByName` cannot resolve qualified names such as `numpy.int64`.
 */
private val NUMERIC_BUILTIN_TYPES = setOf(PyNames.TYPE_INT, PyNames.TYPE_FLOAT, PyNames.TYPE_COMPLEX)

private val NEW_STYLE_FORMAT_CONVERSIONS = mapOf(
  's' to setOf("str"),
  'b' to setOf("int"),
  'c' to setOf("int"),
  'd' to setOf("int"),
  'o' to setOf("int"),
  'x' to setOf("int"),
  'X' to setOf("int"),
  'n' to NUMERIC_BUILTIN_TYPES,
  'e' to NUMERIC_BUILTIN_TYPES,
  'E' to NUMERIC_BUILTIN_TYPES,
  'f' to NUMERIC_BUILTIN_TYPES,
  'F' to NUMERIC_BUILTIN_TYPES,
  'g' to NUMERIC_BUILTIN_TYPES,
  'G' to NUMERIC_BUILTIN_TYPES,
  '%' to setOf("int", "float"),
)


/**
 * Fully qualified names of types whose `__format__` override is trusted to accept the given presentation [typeChar],
 * even though the type is not one of the resolvable builtins (e.g. `decimal.Decimal`, `fractions.Fraction`, numpy scalars).
 */
private fun allowedFormatOverrideQNames(typeChar: Char): Set<String> = when (typeChar) {
  'b', 'c', 'd', 'o', 'x', 'X' -> KNOWN_INT_TYPES
  'e', 'E', 'f', 'F', 'g', 'G', 'n' -> KNOWN_COMPLEX_TYPES
  '%' -> KNOWN_DECIMAL_TYPES
  's' -> setOf(PyNames.FQN.STR)
  else -> emptySet()
}

/** Zero padding is not here, because `str` accepts it since Python 3.10. */
private val NUMERIC_ONLY_OPTION_KINDS = setOf(
  PyFormatSpecComponentKind.SIGN,
  PyFormatSpecComponentKind.ALTERNATE_FORM,
)

private val BUILTIN_FORMAT_OWNERS = setOf(PyNames.FQN.INT, PyNames.FQN.FLOAT, PyNames.FQN.COMPLEX, PyNames.FQN.STR)

/** The type chars with which `int.__format__` formats the value as an integer. Without a type char, it also does so. */
private const val INTEGER_TYPE_CHARS = "bcdoxXn"

private const val REPR_ENUM = "enum.ReprEnum"

private enum class BuiltinFormatViolationKind {
  /** A precision for a type that rejects it. */
  PRECISION,

  /** An option that the type rejects. */
  OPTION,

  /** An option that the type accepts, but not together with the type char. */
  OPTION_WITH_TYPE_CHAR,
}

/** A part of a spec that `format()` of a builtin rejects. [startOffset] and [endOffset] are offsets in the decoded spec. */
private data class BuiltinFormatViolation(val kind: BuiltinFormatViolationKind, val text: String, val startOffset: Int, val endOffset: Int)

/**
 * Finds a part of [components] that `format()` of [formatOwner] rejects, or returns `null`.
 * [formatOwner] is one of [BUILTIN_FORMAT_OWNERS]. [components] match the grammar, and [typeChar] is valid for the type.
 * When the spec has more than one error, the result can be another error than the one that CPython reports first.
 * Most checks ignore a grouping char after the precision mark, because CPython 3.14 ignores it there.
 */
private fun findBuiltinFormatViolation(
  formatOwner: String,
  components: List<PyFormatSpecComponent>,
  typeChar: Char?,
): BuiltinFormatViolation? {
  val precisionMark = components.firstOrNull { it.kind == PyFormatSpecComponentKind.PRECISION_MARK }
  val precision = components.firstOrNull { it.kind == PyFormatSpecComponentKind.PRECISION }
  val precisionStart = precisionMark?.startOffset ?: Int.MAX_VALUE

  fun option(kind: PyFormatSpecComponentKind, text: String?, beforePrecision: Boolean): PyFormatSpecComponent? =
    components.firstOrNull {
      it.kind == kind && (text == null || it.text == text) && !(beforePrecision && it.startOffset > precisionStart)
    }

  fun violation(kind: BuiltinFormatViolationKind, component: PyFormatSpecComponent) =
    BuiltinFormatViolation(kind, component.text, component.startOffset, component.endOffset)

  fun forType(kind: PyFormatSpecComponentKind, text: String? = null, beforePrecision: Boolean = false) =
    option(kind, text, beforePrecision)?.let { violation(BuiltinFormatViolationKind.OPTION, it) }

  fun withTypeChar(kind: PyFormatSpecComponentKind, text: String? = null, beforePrecision: Boolean = false) =
    option(kind, text, beforePrecision)?.let { violation(BuiltinFormatViolationKind.OPTION_WITH_TYPE_CHAR, it) }

  fun groupingWithLocaleType() = if (typeChar == 'n') withTypeChar(PyFormatSpecComponentKind.GROUPING) else null

  fun precision(): BuiltinFormatViolation? {
    if (precisionMark == null || precision == null) return null
    return BuiltinFormatViolation(BuiltinFormatViolationKind.PRECISION, precisionMark.text + precision.text, precisionMark.startOffset,
                                  precision.endOffset)
  }

  return when (formatOwner) {
    PyNames.FQN.STR -> forType(PyFormatSpecComponentKind.ALIGN, "=")
                       ?: forType(PyFormatSpecComponentKind.COERCE_NEGATIVE_ZERO)
                       ?: forType(PyFormatSpecComponentKind.GROUPING, "_", beforePrecision = true)
    // CPython takes a `0` fill for zero padding.
    PyNames.FQN.COMPLEX -> forType(PyFormatSpecComponentKind.ALIGN, "=")
                           ?: forType(PyFormatSpecComponentKind.ZERO_PADDING)
                           ?: forType(PyFormatSpecComponentKind.FILL, "0")
                           ?: groupingWithLocaleType()
    PyNames.FQN.FLOAT -> groupingWithLocaleType()
    PyNames.FQN.INT -> when {
      // `int` formats the value as a `float` for a float type char, such as `f` or `%`.
      typeChar != null && typeChar !in INTEGER_TYPE_CHARS -> null
      else -> precision()
              ?: forType(PyFormatSpecComponentKind.COERCE_NEGATIVE_ZERO)
              ?: when (typeChar) {
                'c' -> withTypeChar(PyFormatSpecComponentKind.SIGN)
                       ?: withTypeChar(PyFormatSpecComponentKind.ALTERNATE_FORM)
                       ?: withTypeChar(PyFormatSpecComponentKind.GROUPING, beforePrecision = true)
                'n' -> groupingWithLocaleType()
                'b', 'o', 'x', 'X' -> withTypeChar(PyFormatSpecComponentKind.GROUPING, ",", beforePrecision = true)
                else -> null
              }
    }
    else -> null
  }
}

/**
 * The spec of a format part as `format()` gets it, after the decoding of the escapes of a non-raw f-string.
 * [text] does not include the `:` separator.
 */
private class DecodedFormatSpec(val text: String, private val sourceStarts: IntArray, private val sourceEnds: IntArray) {
  /** The range in the format part of the source of [component]. An escape gives its whole source. */
  fun sourceRange(component: PyFormatSpecComponent): TextRange = sourceRange(component.startOffset, component.endOffset)

  /** The range in the format part of the source of the decoded chars from [startOffset] to [endOffset]. */
  fun sourceRange(startOffset: Int, endOffset: Int): TextRange = TextRange(sourceStarts[startOffset], sourceEnds[endOffset - 1])
}

/**
 * Decodes the spec of [formatPart]. Returns `null` when the decoder keeps a `\N{...}` escape of a non-raw f-string,
 * because the JDK does not know the name, so the spec that `format()` gets is unknown.
 */
private fun decodeFormatSpec(formatPart: PyFStringFragmentFormatPart): DecodedFormatSpec? {
  val stringElement = PsiTreeUtil.getParentOfType(formatPart, PyFormattedStringElement::class.java) ?: return null
  val decoder = PyStringLiteralDecoder(stringElement)
  val stringStart = stringElement.textRange.startOffset
  val formatPartStart = formatPart.textRange.startOffset
  val text = StringBuilder()
  val starts = mutableListOf<Int>()
  val ends = mutableListOf<Int>()
  for (token in formatPart.node.getChildren(PyTokenTypes.FSTRING_TEXT_TOKENS)) {
    for (fragment in decoder.decodeRange(token.textRange.shiftLeft(stringStart))) {
      val value = fragment.second
      if (!stringElement.isRaw && value.startsWith("\\N{")) return null
      val sourceRange = fragment.first.shiftRight(stringStart - formatPartStart)
      val isEscape = sourceRange.length != value.length
      for (i in value.indices) {
        starts.add(if (isEscape) sourceRange.startOffset else sourceRange.startOffset + i)
        ends.add(if (isEscape) sourceRange.endOffset else sourceRange.startOffset + i + 1)
      }
      text.append(value)
    }
  }
  return DecodedFormatSpec(text.toString(), starts.toIntArray(), ends.toIntArray())
}
