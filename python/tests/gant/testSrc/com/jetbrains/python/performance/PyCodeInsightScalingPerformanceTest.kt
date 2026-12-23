// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.performance

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.python.community.testFramework.performance.PyPerfProbe
import com.intellij.testFramework.PerformanceUnitTest
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache
import com.jetbrains.python.codeInsight.controlflow.PyControlFlowBuilder
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtilCore
import com.jetbrains.python.codeInsight.dataflow.scope.impl.ScopeImpl
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyRedeclarationInspection
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import com.jetbrains.python.inspections.PyUnboundLocalVariableInspection
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyArgumentList
import com.jetbrains.python.psi.PyAugAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.impl.PyClassImpl
import com.jetbrains.python.psi.impl.PyFunctionImpl
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyClassTypeImpl
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

/**
 * Checks how the work of the native Python code insight grows with the size of a generated input.
 *
 * A scenario has a gate, a benchmark, or both. The gate runs in the normal suite. It counts the work for small sizes
 * and checks the growth with [assertGrowth]. The benchmark is a [PerformanceUnitTest]. It measures one large size with
 * [com.intellij.python.community.testFramework.performance.PyPerfProbe], and IJ Perf tracks its time. The flow
 * inspections have no gate, because no counter sees the work of their scope analysis.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Performance
@TestFor(classes = [PyCodeInsightCounters::class, PyControlFlowBuilder::class])
class PyCodeInsightScalingPerformanceTest : PyCodeInsightTestCase() {

  @JvmField
  @RegisterExtension
  val perf = PyPerfProbeExtension { myFixture }

  @Test
  @TestFor(issues = ["PY-92686"])
  fun `isinstance narrowing grows linearly`() {
    assertGrowth("narrowing/evaluations", NARROWING_SIZES, PyGrowth.LINEAR) { narrowingWork(it)[Counter.GET_TYPE_EVALUATIONS] }
    assertGrowth("narrowing/match steps", NARROWING_SIZES, PyGrowth.LINEAR, PyKnownDefect("PY-92686", PyGrowth.QUADRATIC)) {
      narrowingWork(it)[Counter.MATCH_STEPS]
    }
  }

  @Test
  fun `isinstance narrowing gives the type of the last block`() {
    val file = configureNarrowing(NARROWING_SIZES.last())
    val type = runReadActionBlocking { TypeEvalContext.codeAnalysis(file.project, file).getType(narrowedReads(file).last())?.name }
    assertEquals("C${NARROWING_SIZES.last() - 1}", type)
  }

  @PerformanceUnitTest
  @Test
  fun `isinstance narrowing benchmark`() {
    val file = configureNarrowing(400)
    val references = narrowedReads(file)
    perf.probe.report(perf.probe.measureScaled("narrowing/n=400") { inferAll(file, references) })
  }

  /**
   * The narrowing check uses a `codeInsightFallback` context when the control flow of the scope has 200 instructions
   * or more. The padding puts the function below and above that limit.
   */
  @Test
  fun `narrowing gives the same types below and above the control flow size limit`() {
    for (padding in listOf(10, 200)) {
      val code = buildString {
        appendLine("""
          from typing import TypeIs

          def is_int(x: object) -> TypeIs[int]: ...

          def f(x: object, y: int | str):
              check = is_int
        """.trimIndent())
        for (i in 0 until padding) appendLine("    p$i = $i")
        appendLine("""
          if check(x):
              r1 = x
          if isinstance(y, int):
              r2 = y
        """.trimIndent().prependIndent("    "))
      }
      val file = myFixture.configureByText("limit_$padding.py", code) as PyFile
      val types = runReadActionBlocking {
        val function = file.findTopLevelFunction("f")!!
        val context = TypeEvalContext.codeAnalysis(file.project, file)
        listOf("r1", "r2").map { name ->
          context.getType(PsiTreeUtil.findChildrenOfType(function, PyTargetExpression::class.java).single { it.name == name })?.name
        }
      }
      assertEquals(listOf("int", "int"), types, "padding=$padding")
    }
  }

  @Test
  @TestFor(issues = ["PY-92771"])
  fun `nested try statements grow the control flow linearly`() {
    assertGrowth("finally_in_try/instructions", DEPTHS, PyGrowth.LINEAR) { controlFlowWork(nestedFinally(it, inFinally = false)) }
    assertGrowth("finally_in_finally/instructions", DEPTHS, PyGrowth.LINEAR, PyKnownDefect("PY-92771")) {
      controlFlowWork(nestedFinally(it, inFinally = true))
    }
  }

  @PerformanceUnitTest
  @Test
  fun `nested try statements benchmark`() {
    for (inFinally in listOf(false, true)) {
      val shape = if (inFinally) "finally_in_finally" else "finally_in_try"
      val file = myFixture.configureByText("$shape.py", nestedFinally(9, inFinally)) as PyFile
      val function = runReadActionBlocking { file.findTopLevelFunction("f")!! }
      perf.probe.report(perf.probe.measureScaled("$shape/depth=9", setup = {}) {
        runReadActionBlocking { PyControlFlowBuilder(LanguageLevel.getLatest()).buildControlFlow(function) }
      })
    }
  }

  @Test
  @TestFor(issues = ["PY-92692"], classes = [ScopeImpl::class])
  fun `module names declared global in functions resolve with linear work`() {
    assertGrowth("nested_globals/scope_visits", NESTED_GLOBALS_SIZES, PyGrowth.LINEAR) { functions ->
      val code = buildString {
        for (i in 0 until functions) {
          appendLine("""
            def f$i():
                global g$i
                g$i = $i
          """.trimIndent())
        }
        for (i in 0 until functions) appendLine("r$i = g$i")
      }
      val file = myFixture.configureByText("nested_globals_$functions.py", code) as PyFile
      val reads = runReadActionBlocking { (0 until functions).map { file.findTopLevelAttribute("r$it")!! } }
      perf.probe.work { inferAll(file, reads) }[Counter.SCOPE_GLOBALS_VISITS]
    }
  }

  @Test
  @TestFor(issues = ["PY-93905"], classes = [ScopeImpl::class])
  fun `module names that no function declares global resolve with linear work`() {
    assertGrowth("module_names/scope_visits", NESTED_GLOBALS_SIZES, PyGrowth.LINEAR) { functions ->
      val code = buildString {
        for (i in 0 until functions) {
          appendLine("""
            def f$i():
                return $i
          """.trimIndent())
        }
        for (i in 0 until functions) appendLine("r$i = f$i")
      }
      val file = myFixture.configureByText("module_names_$functions.py", code) as PyFile
      val reads = runReadActionBlocking { (0 until functions).map { file.findTopLevelAttribute("r$it")!! } }
      perf.probe.work { inferAll(file, reads) }[Counter.SCOPE_GLOBALS_VISITS]
    }
  }

  @Test
  @TestFor(issues = ["PY-93905"], classes = [ScopeImpl::class])
  fun `a scope knows the names that its nested scopes declare global at any depth`() {
    val file = myFixture.configureByText("a.py", """
      def f():
          def inner():
              global g, only_declared
              g = 1

      def h():
          global own
          own = 1
          x = 1

      def k():
          y = 1
    """.trimIndent()) as PyFile
    runReadActionBlocking {
      val (f, h, k) = listOf("f", "h", "k").map { ControlFlowCache.getScope(file.findTopLevelFunction(it)!!) }
      val module = ControlFlowCache.getScope(file)
      val names = listOf("g", "only_declared", "own", "x")
      assertEquals(listOf(true, true, true, false), names.map(module::isGlobal))
      assertEquals(listOf(true, true, false, false), names.map(f::isGlobal))
      assertEquals(listOf(false, false, true, false), names.map(h::isGlobal))
      assertEquals(listOf(true, true, true, false), listOf(module, f, h, k).map { it.hasGlobals() })
    }
  }

  @Test
  @TestFor(issues = ["PY-92692"], classes = [ScopeImpl::class])
  fun `the module scope gives the global declarations of a name in all nested functions in source order`() {
    val file = myFixture.configureByText("a.py", """
      def f():
          global g
          g = 1

          def inner():
              global g
              g = 2

      def h():
          global g
          g = 3
    """.trimIndent()) as PyFile
    val declarations = runReadActionBlocking {
      ControlFlowCache.getScope(file).getNamedElements("g", true).map {
        "${PsiTreeUtil.getParentOfType(it, PyFunction::class.java)?.name}: ${it.parent.text}"
      }
    }
    assertEquals(listOf("f: global g", "f: g = 1", "inner: global g", "inner: g = 2", "h: global g", "h: g = 3"), declarations)
  }

  @PerformanceUnitTest
  @Test
  fun `flow inspections on many local names benchmark`() {
    for ((name, inspection) in FLOW_INSPECTIONS) {
      configureNames(2000)
      myFixture.enableInspections(inspection)
      try {
        perf.probe.report(perf.probe.measureScaled("names_$name/n=2000") { perf.probe.highlight() })
      }
      finally {
        myFixture.disableInspections(inspection)
      }
    }
  }

  @Test
  @TestFor(issues = ["PY-93781"])
  fun `type inference of a generic call grows linearly with the type parameters`() {
    assertGrowth("generic_call/traversal visits", TYPE_PARAMETER_SIZES, PyGrowth.LINEAR) { typeParameters ->
      val (file, target) = configureGenericCall(typeParameters)
      perf.probe.work { inferAll(file, listOf(target)) }[Counter.TYPE_TRAVERSAL_VISITS]
    }
  }

  @Test
  @TestFor(issues = ["PY-93781"])
  fun `type inference of a generic call binds each type parameter`() {
    val typeParameters = TYPE_PARAMETER_SIZES.last()
    val (file, target) = configureGenericCall(typeParameters)
    val type = runReadActionBlocking { TypeEvalContext.codeAnalysis(file.project, file).getType(target)?.name }
    assertEquals((0 until typeParameters).joinToString(", ", "(", ")") { "Literal[$it]" }, type)
  }

  @Test
  fun `overload resolution grows linearly with the overloads`() {
    for (arguments in listOf(1, 4)) {
      assertGrowth("overloads_m=$arguments/candidates", OVERLOAD_SIZES, PyGrowth.LINEAR) { overloads ->
        val (file, targets) = configureOverloads(overloads, arguments)
        perf.probe.work { inferAll(file, targets) }[Counter.OVERLOAD_CANDIDATES_CHECKED]
      }
    }
  }

  @Test
  fun `overload resolution picks the matching overload`() {
    val overloads = OVERLOAD_SIZES.last()
    val (file, targets) = configureOverloads(overloads, arguments = 4)
    val type = runReadActionBlocking { TypeEvalContext.codeAnalysis(file.project, file).getType(targets.last())?.name }
    assertEquals("A${overloads - 1}", type)
  }

  @Test
  @TestFor(issues = ["PY-94632"], classes = [PyTypeChecker::class])
  fun `a protocol match stops at a missing member`() {
    assertGrowth("protocol_missing_member/match steps", OVERLOAD_SIZES, PyGrowth.CONSTANT) { overloads ->
      val file = configureProtocolWithMissingMember(overloads)
      var matches = true
      val steps = perf.probe.work {
        matches = runReadActionBlocking {
          PyTypeChecker.matchUncached(PyClassTypeImpl(file.findTopLevelClass("P")!!, false),
                                      PyClassTypeImpl(file.findTopLevelClass("C")!!, false),
                                      TypeEvalContext.codeAnalysis(file.project, file))
        }
      }[Counter.MATCH_STEPS]
      assertFalse(matches, "C has no method missing")
      steps
    }
  }

  /** A protocol `P` and a class `C` with the same `N` overloads of `__getitem__`. `C` has no method `missing` of `P`. */
  private fun configureProtocolWithMissingMember(overloads: Int): PyFile {
    val code = buildString {
      appendLine("from typing import Protocol, overload")
      appendLine()
      for (i in 0 until overloads) appendLine("class A$i: pass")
      val getItem = (0 until overloads).joinToString("\n") { "@overload\ndef __getitem__(self, key: A$it) -> A$it: ..." }
      appendLine()
      appendLine("class P(Protocol):")
      appendLine(getItem.prependIndent("    "))
      appendLine("    def missing(self) -> None: ...")
      appendLine()
      appendLine("class C:")
      appendLine(getItem.prependIndent("    "))
      appendLine("    def __getitem__(self, key): ...")
    }
    return myFixture.configureByText("protocol_$overloads.py", code) as PyFile
  }

  @Test
  @TestFor(issues = ["PY-94632"], classes = [PyTypingTypeProvider::class])
  fun `the calls of a generic function parse the default and the bound of its type parameter once`() {
    for (calls in OVERLOAD_SIZES) {
      val code = buildString {
        appendLine("def f[T: int = int](x: T) -> T: ...")
        appendLine()
        for (i in 0 until calls) appendLine("r$i = f($i)")
      }
      val file = myFixture.configureByText("type_parameter_$calls.py", code) as PyFile
      val targets = runReadActionBlocking { (0 until calls).map { file.findTopLevelAttribute("r$it")!! } }
      assertEquals(1L, perf.probe.work { inferAll(file, targets) }[Counter.TYPE_PARAMETER_FRAGMENT_PARSES], "calls=$calls")
    }
  }

  /**
   * The key of the cache of the type parameters of a class holds the type context, but not the stack of the type
   * aliases that the evaluation runs inside of, so an evaluation under an alias takes the bypass and computes them
   * again. That is the state of almost every `collectTypeParameters` stack of a loaded editor: of the 1630 such stacks
   * of the snapshots of PY-94137, 1260 are under `getTypeFromTypeAlias` and 3 are under neither an alias nor a
   * recursion guard. A gate that queries a class at the top level never reaches the bypass.
   *
   * It fails today at one evaluation per level of the chain, and it holds once PY-95169 is fixed.
   */
  @Test
  @TestFor(issues = ["PY-94137", "PY-95169"], classes = [PyTypingTypeProvider::class])
  fun `a chain of type aliases over one generic class evaluates its type parameters once`() {
    assertGrowth("type_alias_chain/type parameter evaluations", ALIAS_DEPTHS, PyGrowth.CONSTANT,
                 PyKnownDefect("PY-95169", PyGrowth.LINEAR)) { depth ->
      aliasChainWork(depth, SITES)[Counter.TYPE_PARAMETER_EVALUATIONS]
    }
  }

  /**
   * The ceiling on the constant that the gate above cannot see. [assertGrowth] reads the exponent of the growth, so
   * work that is ten times larger at every depth keeps its shape and stays green; this bound is the one that catches
   * it. A bypass costs exactly one evaluation, so the chain takes one per level today and the bound holds with no
   * slack.
   *
   * It is not a signal of the fix of PY-95169, because no bypass at all satisfies it too. The gate above is the one
   * that fails once the evaluations become constant.
   */
  @Test
  @TestFor(issues = ["PY-94137", "PY-95169"], classes = [PyTypingTypeProvider::class])
  fun `a query under a type alias bypasses the cache at most once per level of the chain`() {
    val depth = ALIAS_DEPTHS.last()
    val work = aliasChainWork(depth, SITES)
    assertExpectation("type_alias_chain/type parameter bypasses",
                      "a chain of $depth aliases bypasses the cache at most $depth times: " +
                      "queries=${work[Counter.TYPE_PARAMETER_QUERIES]} " +
                      "evaluations=${work[Counter.TYPE_PARAMETER_EVALUATIONS]} bypasses=${work[Counter.TYPE_PARAMETER_BYPASSES]}",
                      work[Counter.TYPE_PARAMETER_BYPASSES] <= depth)
  }

  @Test
  @TestFor(issues = ["PY-94137"], classes = [PyTypingTypeProvider::class])
  fun `the uses of a type alias share the evaluation of the type parameters of its class`() {
    assertGrowth("type_alias_uses/type parameter evaluations", ALIAS_USE_SIZES, PyGrowth.CONSTANT) { uses ->
      aliasChainWork(ALIAS_DEPTHS.first(), uses)[Counter.TYPE_PARAMETER_EVALUATIONS]
    }
  }

  /**
   * The gates above count the work of the chain, so they also need to say what the chain means. The pair is the type of
   * the annotation `r0: A(depth-1)` and the type of the member read through it. `PyType.name` gives the bare class name
   * of a parameterized type, so the arguments only show through the renderer of the documentation.
   */
  @Test
  fun `a chain of type aliases gives the type of the innermost parameter`() {
    val names = (1..4).map { depth ->
      val (file, targets) = configureAliasChain(depth, uses = 1)
      runReadActionBlocking {
        val context = TypeEvalContext.codeAnalysis(file.project, file)
        val annotation = PythonDocumentationProvider.getTypeName(context.getType(file.findTopLevelAttribute("r0")!!), context)
        val member = PythonDocumentationProvider.getTypeName(context.getType(targets.single()), context)
        "$depth: $annotation / $member"
      }
    }
    // A0 is C[int], and each further alias wraps the previous one, so the member of an A(n) has the type A(n-1).
    assertEquals(listOf("1: C[int] / int",
                        "2: C[C[int]] / C[int]",
                        "3: C[C[C[int]]] / C[C[int]]",
                        "4: C[C[C[C[int]]]] / C[C[C[int]]]"), names)
  }

  private fun aliasChainWork(depth: Int, uses: Int): PyPerfProbe.Work {
    val (file, targets) = configureAliasChain(depth, uses)
    return perf.probe.work { inferAll(file, targets) }
  }

  /**
   * A generic class `C`, a chain of `N` type aliases over it, and [uses] reads of a member through the last alias.
   * The returned targets hold the member type, so their evaluation unwinds the whole chain.
   */
  private fun configureAliasChain(depth: Int, uses: Int): Pair<PyFile, List<PyTargetExpression>> {
    val code = buildString {
      appendLine("""
        class C[T]:
            def get(self) -> T: ...

        type A0 = C[int]
      """.trimIndent())
      for (i in 1 until depth) appendLine("type A$i = C[A${i - 1}]")
      appendLine()
      for (k in 0 until uses) {
        appendLine("r$k: A${depth - 1} = C()")
        appendLine("v$k = r$k.get()")
      }
    }
    val file = myFixture.configureByText("alias_chain_${depth}_$uses.py", code) as PyFile
    return file to runReadActionBlocking { (0 until uses).map { file.findTopLevelAttribute("v$it")!! } }
  }

  /**
   * What a user feels while typing is not the cold highlighting but the one after each keystroke. An edit inside one
   * function body invalidates the type contexts of the file, and the next pass re-infers what it had. The gate holds
   * the ratio of the two, not the absolute work, so it does not depend on the machine or on the size of the stubs.
   */
  @Test
  @TestFor(issues = ["PY-83189"])
  fun `a highlighting after a one-character edit re-infers less than a cold highlighting`() {
    val file = configureGenericCalls(EDIT_FUNCTIONS)
    val inspection = PyTypeCheckerInspection()
    myFixture.enableInspections(inspection)
    try {
      val cold = perf.probe.work { perf.probe.highlight() }.counters[Counter.GET_TYPE_EVALUATIONS]
      val offset = runReadActionBlocking {
        file.findTopLevelFunction("f0")!!.statementList.statements.first().textRange.endOffset
      }
      // No cold() here: the edit has to meet the caches that the first highlighting filled.
      val edit = perf.probe.work(setup = {}) {
        perf.probe.type(offset, " ")
        perf.probe.highlight()
      }.counters[Counter.GET_TYPE_EVALUATIONS]
      // What the issue asks for. It fails today, and it holds once the type contexts survive an edit outside the scope
      // they hold. A tighter bound would not be a gate: the ratio itself is not stable between runs of the same code,
      // 0.79, 0.94 and 0.76 on three runs of this file, so only a bound far from all of them says anything.
      assertExpectation("edit_vs_cold/getType evaluations",
                        "an edit re-infers at most half of a cold highlighting: cold=$cold edit=$edit",
                        edit * 2 <= cold, PyKnownDefect("PY-83189"))
    }
    finally {
      myFixture.disableInspections(inspection)
    }
  }

  /** `N` functions that each build and read back a generic value, so a cold highlighting infers all of them. */
  private fun configureGenericCalls(functions: Int): PyFile {
    val code = buildString {
      appendLine("""
        class Box[T]:
            def __init__(self, value: T): ...
            def get(self) -> T: ...

        def make[T](value: T) -> Box[T]: ...
      """.trimIndent())
      for (i in 0 until functions) {
        appendLine("""
          def f$i(x: int, y: str):
              b = make(x)
              c = make(y)
              d = make(b.get())
              return d.get(), c.get(), b.get()
        """.trimIndent())
      }
    }
    return myFixture.configureByText("generic_calls_$functions.py", code) as PyFile
  }

  @PerformanceUnitTest
  @Test
  fun `overload resolution benchmark`() {
    for (arguments in listOf(1, 4)) {
      val (file, targets) = configureOverloads(200, arguments)
      perf.probe.report(perf.probe.measureScaled("overloads_m=$arguments/n=200") { inferAll(file, targets) })
    }
  }

  @Test
  fun `type checking of a literal union grows linearly with the literals`() {
    assertGrowth("union/match steps", UNION_SIZES, PyGrowth.LINEAR) { literals ->
      configureUnion(literals)
      highlightWork(PyTypeCheckerInspection())[Counter.MATCH_STEPS]
    }
  }

  @PerformanceUnitTest
  @Test
  fun `type checking of a literal union benchmark`() {
    val inspection = PyTypeCheckerInspection()
    configureUnion(200)
    myFixture.enableInspections(inspection)
    try {
      perf.probe.report(perf.probe.measureScaled("union/n=200") { perf.probe.highlight() })
    }
    finally {
      myFixture.disableInspections(inspection)
    }
  }

  @Test
  @TestFor(classes = [PyFunctionImpl::class])
  fun `the modifiers of the methods of a class grow linearly with the methods`() {
    assertGrowth("method_modifiers_ast/sibling visits", METHOD_SIZES, PyGrowth.LINEAR) { methods ->
      val file = myFixture.configureByText("methods_ast_$methods.py", classWithMethods(methods)) as PyFile
      runReadActionBlocking { file.node }
      methodModifiersWork(file)[Counter.FUNCTION_MODIFIER_SIBLING_VISITS]
    }
    assertGrowth("method_modifiers_stub/sibling visits", METHOD_SIZES, PyGrowth.LINEAR) { methods ->
      val file = myFixture.addFileToProject("methods_stub_$methods.py", classWithMethods(methods)) as PyFile
      val work = methodModifiersWork(file)
      assertEquals(0, work.astLoads.projectFiles, "The stub gives the methods")
      work[Counter.FUNCTION_MODIFIER_SIBLING_VISITS]
    }
  }

  private fun methodModifiersWork(file: PyFile): PyPerfProbe.Work = perf.probe.work {
    runReadActionBlocking {
      val methods = file.findTopLevelClass("A")!!.methods
      repeat(2) { methods.forEach { it.modifier } }
    }
  }

  /** No counter sees the lookup of a scope owner. A lookup that walks the statements allocates an array of them. */
  @Test
  @TestFor(classes = [ScopeUtilCore::class])
  fun `the scope owners of the elements of a function grow linearly with its statements`() {
    assertGrowth("scope_owners/allocated bytes", STATEMENT_SIZES, PyGrowth.LINEAR) { statements ->
      val code = buildString {
        appendLine("def f():")
        for (i in 0 until statements) appendLine("    v$i = $i")
      }
      val file = myFixture.configureByText("scope_owners_$statements.py", code) as PyFile
      val elements = runReadActionBlocking {
        val function = file.findTopLevelFunction("f")!!
        val targets = PsiTreeUtil.findChildrenOfType(function, PyTargetExpression::class.java)
        assertEquals(statements, targets.size)
        targets.toList()
      }
      perf.probe.work {
        runReadActionBlocking { elements.forEach { assertEquals("f", (ScopeUtil.getScopeOwner(it) as PyFunction).name) } }
      }.callingThreadAllocatedBytes
    }
  }

  /** No counter sees the walk over the members of a class. A lookup that walks them allocates a list of them. */
  @Test
  @TestFor(classes = [PyClassImpl::class])
  fun `the lookups of the members of a class grow linearly with the members`() {
    assertGrowth("class_members/allocated bytes", MEMBER_SIZES, PyGrowth.LINEAR) { members ->
      val code = buildString {
        appendLine("class A:")
        for (i in 0 until members) {
          appendLine("    a$i = $i")
          appendLine("    def m$i(self): ...")
        }
      }
      val file = myFixture.configureByText("class_members_$members.py", code) as PyFile
      runReadActionBlocking { file.node }
      perf.probe.work {
        runReadActionBlocking {
          val cls = file.findTopLevelClass("A")!!
          val context = TypeEvalContext.codeAnalysis(file.project, file)
          val resolveContext = PyResolveContext.defaultContext(context)
          val type = PyClassTypeImpl(cls, false)
          for (i in 0 until members) {
            assertEquals(null, cls.findProperty("m$i", true, context))
            assertEquals(1, type.resolveMember("m$i", null, AccessDirection.READ, resolveContext)?.size)
            assertEquals(1, type.resolveMember("a$i", null, AccessDirection.READ, resolveContext)?.size)
          }
        }
      }.callingThreadAllocatedBytes
    }
  }

  @Test
  @TestFor(classes = [PyClassImpl::class])
  fun `an own member of a class hides the property of its ancestor until an edit removes the member`() {
    val file = myFixture.configureByText("hidden_properties.py", """
      class Base:
          @property
          def by_method(self): ...
          @property
          def by_attribute(self): ...
          @property
          def by_slot(self): ...
          @property
          def visible(self): ...

      class A(Base):
          __slots__ = ["by_slot"]
          by_attribute = 1
          def by_method(self): ...
    """.trimIndent()) as PyFile

    fun inheritedProperties(): List<String> = runReadActionBlocking {
      val cls = file.findTopLevelClass("A")!!
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      listOf("by_method", "by_attribute", "by_slot", "visible").filter { cls.findProperty(it, true, context) != null }
    }

    assertEquals(listOf("visible"), inheritedProperties())
    WriteCommandAction.runWriteCommandAction(file.project) {
      file.findTopLevelClass("A")!!.findMethodByName("by_method", false, null)!!.delete()
    }
    assertEquals(listOf("by_method", "visible"), inheritedProperties())
  }

  /** The lookup stops at the first class-level name of another owner, so it must not reach the class attribute. */
  @Test
  @TestFor(classes = [PyClassImpl::class])
  fun `an instance attribute hides the class attribute of its name for a reference in the class body`() {
    val file = myFixture.configureByText("attribute_in_class_body.py", """
      from __future__ import annotations
      from typing import TYPE_CHECKING

      class C:
          unrelated = 0
          x = ""

          def __init__(self):
              self.x = 1

          if TYPE_CHECKING:
              value: C
              result = value.x
    """.trimIndent()) as PyFile
    val scopes = runReadActionBlocking {
      val reference = PsiTreeUtil.findChildrenOfType(file, PyReferenceExpression::class.java).single { it.name == "x" && it.isQualified }
      val resolveContext = PyResolveContext.defaultContext(TypeEvalContext.codeAnalysis(file.project, file))
      reference.getReference(resolveContext).multiResolve(false).map { (ScopeUtil.getScopeOwner(it.element!!) as PyFunction?)?.name }
    }
    assertEquals(listOf("__init__"), scopes)
  }

  /** The stub and the tree disagree on the target of a class-level loop, and the tree loads with no PSI change. */
  @Test
  @TestFor(classes = [PyClassImpl::class])
  fun `the own names of a class follow the load of its tree`() {
    val file = myFixture.addFileToProject("loop_target_in_class.py", """
      class Base:
          @property
          def x(self): ...

      class Child(Base):
          for x in (1,): pass
    """.trimIndent()) as PyFile

    fun propertyAgreesWithAttribute(): Boolean = runReadActionBlocking {
      val child = file.findTopLevelClass("Child")!!
      val hidden = child.findClassAttribute("x", false, null) != null
      val property = child.findProperty("x", true, TypeEvalContext.codeAnalysis(file.project, file))
      (property == null) == hidden
    }

    val hadStub = runReadActionBlocking { (file.findTopLevelClass("Child") as PyClassImpl).stub != null }
    val beforeLoad = propertyAgreesWithAttribute()
    runReadActionBlocking { file.node }
    assertEquals(listOf(true, true, true), listOf(hadStub, beforeLoad, propertyAgreesWithAttribute()))
  }

  @Test
  @TestFor(classes = [PyClassImpl::class])
  fun `a class resolves its decorator once for all lookups of its metaclass`() {
    val file = myFixture.configureByText("decorated_class.py", """
      import functools

      @functools.total_ordering
      class A: ...
    """.trimIndent()) as PyFile
    runReadActionBlocking { file.node }
    val work = perf.probe.work {
      runReadActionBlocking {
        val cls = file.findTopLevelClass("A")!!
        val context = TypeEvalContext.codeAnalysis(file.project, file)
        repeat(50) { assertEquals(null, cls.getMetaClassType(false, context)) }
      }
    }
    assertEquals(1, work[Counter.CLASS_DECORATOR_METACLASS_RESOLVES])
  }

  @Test
  @TestFor(classes = [PyClassImpl::class])
  fun `the metaclass of a six decorator follows an edit of the import`() {
    val file = myFixture.configureByText("six_metaclass.py", """
      from six import add_metaclass as with_meta

      class Meta(type): ...

      @with_meta(Meta)
      class A: ...
    """.trimIndent()) as PyFile

    fun metaClass(): String? = runReadActionBlocking {
      file.findTopLevelClass("A")!!.getMetaClassType(false, TypeEvalContext.codeAnalysis(file.project, file))?.name
    }

    assertEquals("Meta", metaClass())
    WriteCommandAction.runWriteCommandAction(file.project) {
      val documentManager = PsiDocumentManager.getInstance(file.project)
      val document = checkNotNull(documentManager.getDocument(file)) { "No document of the file" }
      document.replaceString(0, "from six import".length, "from other import")
      documentManager.commitDocument(document)
    }
    assertEquals(null, metaClass())
  }

  private fun classWithMethods(methods: Int): String = buildString {
    appendLine("class A:")
    for (i in 0 until methods) appendLine("    def m$i(self): ...")
  }

  @PerformanceUnitTest
  @Test
  @TestFor(issues = ["PY-94003"], classes = [PyTypeCheckerInspection::class])
  fun `argument matching benchmark`() {
    val inspection = PyTypeCheckerInspection()
    val largeFile = configureCalls(150)
    perf.probe.inferAll(largeFile)
    myFixture.enableInspections(inspection)
    try {
      perf.probe.report(perf.probe.measureScaled("argument_matching/cold_highlighting/n=150") { perf.probe.highlight() })
    }
    finally {
      myFixture.disableInspections(inspection)
    }

    val smallFile = configureCalls(20)
    var problems = emptyList<String>()
    perf.probe.report(
      perf.probe.measureScaled(
        "argument_matching/inspection_after_inference/n=20",
        setup = { perf.probe.cold(); perf.probe.inferAll(smallFile) },
      ) {
        problems = checkCallSitesOnCallingThread(smallFile, inspection)
      }
    )
    assertEquals(emptyList<String>(), problems)
  }

  private fun narrowingWork(blocks: Int) = configureNarrowing(blocks).let { file ->
    val references = narrowedReads(file)
    perf.probe.work { inferAll(file, references) }
  }

  /** `N` classes and one function with `N` `isinstance` blocks. Each block reads the narrowed parameter. */
  private fun configureNarrowing(blocks: Int): PyFile {
    val code = buildString {
      for (i in 0 until blocks) appendLine("class C$i: pass")
      appendLine()
      appendLine("def f(x: object):")
      for (i in 0 until blocks) {
        appendLine("""
          if isinstance(x, C$i):
              r$i = x
        """.trimIndent().prependIndent("    "))
      }
    }
    return myFixture.configureByText("narrowing_$blocks.py", code) as PyFile
  }

  /** The reads of `x` in the `r = x` statements, without the `isinstance` arguments. */
  private fun narrowedReads(file: PyFile): List<PyReferenceExpression> = runReadActionBlocking {
    PsiTreeUtil.findChildrenOfType(file.findTopLevelFunction("f"), PyReferenceExpression::class.java)
      .filter { it.text == "x" && it.parent !is PyArgumentList }
  }

  private fun controlFlowWork(code: String): Long {
    val file = myFixture.configureByText("finally.py", code) as PyFile
    val function = runReadActionBlocking { file.findTopLevelFunction("f")!! }
    return perf.probe.work(setup = {}) {
      runReadActionBlocking { PyControlFlowBuilder(LanguageLevel.getLatest()).buildControlFlow(function) }
    }[Counter.CFG_INSTRUCTIONS]
  }

  /**
   * One function with `try`/`finally` statements nested [depth] times. The nested statement is in the `finally` body
   * when [inFinally] is true, and in the `try` body otherwise.
   */
  private fun nestedFinally(depth: Int, inFinally: Boolean): String = buildString {
    appendLine("def f(c):")
    fun block(level: Int) {
      val indent = "    ".repeat(level + 1)
      if (level == depth) {
        appendLine("${indent}x = c")
        return
      }
      appendLine("${indent}try:")
      if (inFinally) appendLine("$indent    y$level = c") else block(level + 1)
      appendLine("${indent}finally:")
      if (inFinally) block(level + 1) else appendLine("$indent    z$level = c")
    }
    block(0)
    appendLine("    return c")
  }

  /**
   * One function with `N` local names. Every tenth name is bound only in a branch, so the unbound inspection has work.
   * Every seventh name is bound twice, so the redeclaration inspection has work. Half of the names are read.
   */
  private fun configureNames(names: Int) {
    val code = buildString {
      appendLine("def f(c):")
      for (i in 0 until names) {
        if (i % 10 == 0) {
          appendLine("""
            if c:
                v$i = $i
          """.trimIndent().prependIndent("    "))
        }
        else {
          appendLine("    v$i = $i")
        }
        if (i % 7 == 0) appendLine("    v$i = c")
      }
      for (i in 0 until names step 2) appendLine("    print(v$i)")
    }
    myFixture.configureByText("names_$names.py", code)
  }

  /** `N` classes, a function with `N` overloads of [arguments] parameters, and twenty calls of it. */
  private fun configureOverloads(overloads: Int, arguments: Int): Pair<PyFile, List<PyTargetExpression>> {
    val code = buildString {
      appendLine("from typing import overload")
      appendLine()
      for (i in 0 until overloads) appendLine("class A$i: pass")
      for (i in 0 until overloads) {
        appendLine("""
          @overload
          def f(${(0 until arguments).joinToString(", ") { "p$it: A$i" }}) -> A$i: ...
        """.trimIndent())
      }
      appendLine("def f(*args): ...")
      appendLine()
      for (k in 0 until SITES) {
        val target = (k * (overloads - 1)) / (SITES - 1)
        appendLine("r$k = f(${(0 until arguments).joinToString(", ") { "A$target()" }})")
      }
    }
    val file = myFixture.configureByText("overloads_${overloads}_$arguments.py", code) as PyFile
    return file to runReadActionBlocking { (0 until SITES).map { file.findTopLevelAttribute("r$it")!! } }
  }

  /** A union of `N` literal types, assigned and passed at fifty sites. A third of the calls pass a `str`. */
  private fun configureUnion(literals: Int) {
    val code = buildString {
      appendLine("""
        from typing import Literal

        L = Literal[${(0 until literals).joinToString(", ") { "\"v$it\"" }}]

        def g(x: L) -> L:
            return x

        def h(y: L, s: str):
      """.trimIndent())
      for (k in 0 until SITES_UNION) {
        appendLine("""
          a$k: L = g(y)
          b$k: L = "v${k % literals}"
          g(s)
        """.trimIndent().prependIndent("    "))
      }
    }
    myFixture.configureByText("union_$literals.py", code)
  }

  /** A function with `N` type parameters, and one call of it whose arguments are generic calls too. */
  private fun configureGenericCall(typeParameters: Int): Pair<PyFile, PyTargetExpression> {
    val indices = 0 until typeParameters
    val code = """
      def f[T](x: T) -> list[T]: ...
      def g[${indices.joinToString(", ") { "T$it" }}](${indices.joinToString(", ") { "a$it: list[T$it]" }}) -> tuple[${indices.joinToString(", ") { "T$it" }}]: ...
      r = g(${indices.joinToString(", ") { "f($it)" }})
    """.trimIndent()
    val file = myFixture.configureByText("generic_call_$typeParameters.py", code) as PyFile
    return file to runReadActionBlocking { file.findTopLevelAttribute("r")!! }
  }

  /** `N` functions with matching generic, overloaded and standard library calls, operators and subscriptions. */
  private fun configureCalls(functions: Int): PyFile {
    val code = buildString {
      appendLine("""
        import os
        import re
        from typing import Iterable

        def ident[T](x: T) -> T: ...
        def first[T](xs: Iterable[T], default: T) -> T: ...
        def f(a: int, b: str, *args: float, **kwargs: bytes) -> list[int]: ...

        class Base:
            def __init__(self, x: int) -> None: ...
      """.trimIndent())
      for (i in 0 until functions) {
        appendLine()
        appendLine("""
          def g$i(d: dict[str, int], xs: list[str], t: tuple[int, str]) -> None:
              max(1, 2)
              d.get('a', 0)
              re.sub(r'a', 'b', 'c')
              ident([1, 2, 3])
              f(1, 's', 1.0, k=b'')
              sum([1, 2])
              sorted(xs, key=lambda x: len(x))
              os.path.join('a', 'b')
              ','.join(xs)
              first(xs, 'x').upper()
              dict(zip(xs, range(len(xs))))
              len(xs) + 1
              'a' in xs
              xs[0]
              t[0]
              n = len(xs)
              n += 1

          class C$i(Base):
              def __init__(self) -> None:
                  super().__init__(1)
        """.trimIndent())
      }
    }
    return myFixture.configureByText("argument_matching_$functions.py", code) as PyFile
  }

  private fun checkCallSitesOnCallingThread(file: PsiFile, inspection: LocalInspectionTool): List<String> = runReadActionBlocking {
    val holder = ProblemsHolder(InspectionManager.getInstance(file.project), file, false)
    val session = LocalInspectionToolSession(file, file.textRange, file.textRange, null)
    val visitor = inspection.buildVisitor(holder, false, session)
    PsiTreeUtil.processElements(file) { element ->
      if (element is PyCallExpression || element is PyBinaryExpression || element is PySubscriptionExpression ||
          element is PyAugAssignmentStatement) {
        element.accept(visitor)
      }
      true
    }
    holder.results.map { it.descriptionTemplate }
  }

  private fun inferAll(file: PyFile, elements: List<PyTypedElement>) {
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      elements.forEach { context.getType(it) }
    }
  }

  /** The work of all threads in one highlighting of the editor file with only [inspection] on. */
  private fun highlightWork(inspection: LocalInspectionTool): PyCodeInsightCounters.Snapshot {
    myFixture.enableInspections(inspection)
    try {
      return perf.probe.work { perf.probe.highlight() }.counters
    }
    finally {
      myFixture.disableInspections(inspection)
    }
  }

  private companion object {
    val NARROWING_SIZES = listOf(50, 100, 200)
    val DEPTHS = listOf(4, 8)
    val OVERLOAD_SIZES = listOf(10, 20, 40)
    val UNION_SIZES = listOf(10, 20, 40)
    val TYPE_PARAMETER_SIZES = listOf(10, 20, 40)
    val ALIAS_DEPTHS = listOf(4, 8, 16)
    val ALIAS_USE_SIZES = listOf(10, 20, 40)
    val NESTED_GLOBALS_SIZES = listOf(25, 50, 100)
    val METHOD_SIZES = listOf(50, 100, 200)
    val MEMBER_SIZES = listOf(100, 200, 400)
    val STATEMENT_SIZES = listOf(500, 1000, 2000)
    const val SITES = 20
    const val EDIT_FUNCTIONS = 40
    const val SITES_UNION = 50

    val FLOW_INSPECTIONS: List<Pair<String, LocalInspectionTool>> = listOf(
      "unused" to PyUnusedLocalVariableInspection(),
      "redeclaration" to PyRedeclarationInspection(),
      "unbound" to PyUnboundLocalVariableInspection(),
    )
  }
}
