// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.junit5.RegistryKey
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.ConstraintPriority
import com.jetbrains.python.psi.types.CspBuilder
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyCallableTypeImpl
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyTypeInferenceCspFactory
import com.jetbrains.python.psi.types.PyTypeVarType
import com.jetbrains.python.psi.types.PyVariance
import com.jetbrains.python.psi.types.SubstitutionsIdentifier
import com.jetbrains.python.psi.types.TaintTrackingCache.Outcome
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test


@TestFor(classes = [PyTypeInferenceCspFactory::class, CspBuilder::class])
@Subsystems.CodeInsight
@Layers.Functional
class PyTypeInferenceCspTest : PyCodeInsightTestCase() {

  // The inspections share one context on several threads, so any of them can solve the call first
  @Test
  @TestFor(issues = ["PY-93781"])
  fun `sequence in a call has its type also after the call is solved`() {
    val file = myFixture.configureByText("a.py", """
      from typing import TypeAliasType
      TA = TypeAliasType("TA", int, type_params=(int,))
    """.trimIndent()) as PyFile
    val type = runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      val call = PsiTreeUtil.findChildOfType(file, PyCallExpression::class.java)!!
      for (mapping in call.multiMapArguments(PyResolveContext.defaultContext(context))) {
        PyTypeInferenceCspFactory.unifyReceiver(mapping, context)
      }
      context.getType(PsiTreeUtil.findChildOfType(call, PyTupleExpression::class.java)!!)?.name
    }
    assertEquals("(int,)", type)
  }

  @Test
  @TestFor(classes = [PyTypeChecker::class])
  fun `csp type comparisons cache ordered type pairs`() {
    val file = myFixture.configureByText("a.py", """
      class A: ...
      class B(A): ...
    """.trimIndent()) as PyFile
    val (first, repeated) = runReadActionBlocking {
      val typeContext = TypeEvalContext.codeAnalysis(file.project, file)
      val classes = PsiTreeUtil.findChildrenOfType(file, PyClass::class.java).associateBy { it.name }
      val base = typeContext.getType(classes["A"]!!)!!
      val derived = typeContext.getType(classes["B"]!!)!!
      val context = TypeEvalContext.codeAnalysis(file.project, file)

      fun solve(): Triple<Boolean, Long, Long> {
        val builder = CspBuilder(context)
        builder.addConstraint(derived, base, PyVariance.INVARIANT, ConstraintPriority.MEDIUM)
        val counts = PyCodeInsightCounters.countOnCurrentThread { builder.solve() }
        return Triple(builder.getSolution().failed, counts[Counter.MATCH_STEPS] ?: 0L, counts["typeMatch", Outcome.HIT])
      }

      solve() to solve()
    }

    assertTrue(first.first)
    assertTrue(repeated.first)
    assertTrue(first.second > 0L)
    assertTrue(first.third < first.second, "The first solve must compute a match")
    assertTrue(repeated.second > 0L)
    assertEquals(repeated.second, repeated.third, "The context cache must answer every repeated request")
  }

  @Test
  @TestFor(issues = ["PY-94328"])
  fun `Callable parameter with an Any bound and the bound of a nested generic call`() = test("""
    from typing import Any, Callable

    def f(x: Any) -> None: ...
    def mkf[I]() -> Callable[[I], None]: ...
    def outer[P](a: Callable[[P], None], b: Callable[[P], None]) -> P: ...

    r1 = outer(f, mkf())
    #└ TYPE Any
    """.trimIndent())

  @Test
  fun `unconstrained variables resolve after concrete sibling constraints`() {
    val file = myFixture.configureByText("a.py", """
      def generic[T](value: T) -> T: ...
      first = generic(1)
      second = generic(2)
      number: int = 1
    """.trimIndent()) as PyFile
    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      val genericFunction = PsiTreeUtil.findChildrenOfType(file, PyFunction::class.java).single()
      val typeParameter = (context.getType(genericFunction) as PyCallableType)
        .getTypeParameters(context)!!.single() as PyTypeVarType
      val calls = PsiTreeUtil.findChildrenOfType(file, PyCallExpression::class.java).toList()
      val firstIdentifier = SubstitutionsIdentifier(calls[0])
      val secondIdentifier = SubstitutionsIdentifier(calls[1])
      val number = PsiTreeUtil.findChildrenOfType(file, PyTargetExpression::class.java).single { it.name == "number" }
      val intType = context.getType(number)!!

      fun solve(withConcreteSibling: Boolean) = CspBuilder(context).let { builder ->
        val first = builder.addInferenceVariable(typeParameter, firstIdentifier)
        val second = builder.addInferenceVariable(typeParameter, secondIdentifier)
        builder.addConstraint(first, second, PyVariance.INVARIANT, ConstraintPriority.MEDIUM)
        builder.addConstraint(second, first, PyVariance.INVARIANT, ConstraintPriority.MEDIUM)
        if (withConcreteSibling) {
          builder.addConstraint(second, intType, PyVariance.INVARIANT, ConstraintPriority.HIGH)
        }
        builder.solve()
        builder.getSolution()
      }

      val unconstrained = solve(withConcreteSibling = false)
      assertFalse(unconstrained.failed)
      assertEquals(PyAnyType.unknown?.name, unconstrained.instantiations[firstIdentifier]!![typeParameter]!!.get()?.name)
      assertEquals(PyAnyType.unknown?.name, unconstrained.instantiations[secondIdentifier]!![typeParameter]!!.get()?.name)

      val constrained = solve(withConcreteSibling = true)
      assertFalse(constrained.failed)
      assertEquals("int", constrained.instantiations[firstIdentifier]!![typeParameter]!!.get()?.name)
      assertEquals("int", constrained.instantiations[secondIdentifier]!![typeParameter]!!.get()?.name)
    }
  }

  @Test
  fun `Simple union via arguments`() = test("""
    def bar[U](a: U, b: U) -> U:
      return None

    r1 = bar(1, "s")
    #└ TYPE Literal[1, "s"]
    """.trimIndent())

  @Test
  fun `Constraint solver simple 2`() = test("""
    class A(): ...
    class B(A): ...
    class C(A): ...

    def bar[U: A|None](a: U, b: U) -> U:
      return None

    r1 = bar(B(), C())
    #└ TYPE B | C
    """.trimIndent())

  @Test
  fun `Constraint solver simple 3`() = test("""
    class A(): ...
    class B(A): ...

    def bar[U: (A,str)](a: U) -> U:
      return ""

    r1 = bar(B())
    #└ TYPE A
    """.trimIndent())

  @Test
  fun `TV with constraints 1`() = test("""
    def compile[AnyStr: (str, int)](pattern: AnyStr) -> list[AnyStr]: ...

    res = compile("s")
    # └ TYPE list[str]
    """.trimIndent())

  @Test
  fun `Unconstrained TV with default 1`() = test("""
    def f[T=int]() -> T: ...

    f()
    # └ TYPE int
    """.trimIndent())

  @Test
  fun `Unconstrained TV with default 2`() = test("""
    def f[T=str](p: int | list[T]) -> T: ...

    f(3)
    #  └ TYPE str
    f([True])
    #       └ TYPE Literal[True]
    """.trimIndent())

  @Test
  fun `Empty tuple`() = test("""
    from typing import Sequence

    def test_seq[T](x: Sequence[T]) -> Sequence[T]:
      return x

    def func8(t3: tuple[()]):
      test_seq(t3)
    #            └ TYPE Sequence[Never]
    """.trimIndent())

  @Test
  @TestCaseOptions(additionalSdkRoots = [SdkRoot("packages")])
  fun `Attrs type per default`() = test("""
    from typing import Any, assert_type
    import attr

    @attr.s
    class B1:
      x = attr.ib()
      y = attr.ib(default=0)
      z = attr.ib(default=attr.Factory(list))

    def f(b1: B1) :
      b1.y
    #    └ TYPE int
      b1.z
    #    └ TYPE list FIXME list[Any] # PY-88142
    """.trimIndent())

  @Test
  fun `Type per overload matching`() = test("""
    from typing import Any, overload

    class Class5[T]:
      @overload
      def __init__(self: "Class5[list[int]]", value: int) -> None: ...
      @overload
      def __init__(self: "Class5[set[str]]", value: str) -> None: ...
      @overload
      def __init__(self, value: T) -> None:
          pass

      def __init__(self, value: Any) -> None:
        pass


    Class5(0)
    #       └ TYPE Class5[list[int]]
    Class5("")
    #        └ TYPE Class5[set[str]]
    """.trimIndent())

  @Test
  fun `Bound from return to argument`() = test("""
    from typing import Callable, Any

    def fooFun[U](f: Callable[[U], Any]) -> U:
      return None

    r0 : str = fooFun(lambda p: p) # currently p is U
    #                           └ TYPE str
    """.trimIndent())

  @Test
  fun `Match union bound 0`() = test("""
    from typing import Callable

    def f2[T](arg: Callable[[T], None]) -> T:
      pass

    def callback(p: int) : ...

    r0 = f2(callback)
    #└ TYPE int
    """.trimIndent())

  @Test
  fun `Match union bound 1`() = test("""
    from typing import Callable

    def f2[T](arg: str | Callable[[T], None]) -> T:
      pass

    def callback(p: int) : ...

    r0 = f2(callback)
    #└ TYPE int
    """.trimIndent())

  @Test
  fun `Match union bound 2`() = test("""
    from typing import Any, Callable, Literal

    def f2[T: int | Callable[[str], int]](arg: T) -> T:
      pass

    my_lambda = lambda s,/: 42
    r0 = f2(my_lambda)
    #└ TYPE (s: Unknown, /) -> Literal[42]
    """.trimIndent())

  @Test
  fun `Match union bound 3`() = test("""
    from typing import Callable

    def f2[T: int | Callable[[str], int]](arg: T) -> T:
      pass

    def callback(p: str, /) -> int : ...

    r = f2(callback)
    #\ TYPE def callback(p: str, /) -> int
    """.trimIndent())

  @Test
  fun `Match union bound 4`() = test("""
    from typing import Any, Callable

    def f2[T=bool](arg: T | Callable[[str], int]) -> T:
      pass

    r = f2(lambda s: 42)
    #\ TYPE bool
    """.trimIndent())

  @Test
  fun `Match constraint`() = test("""
    from typing import Any, Callable

    def f2[T: (int, Callable[[str], str])](arg: T) -> T:
      pass

    r = f2(lambda s: s)
    #\ TYPE (str) -> str
    """.trimIndent())

  @Test
  fun `Nested type variables 4a`() = test("""
    class A: ...
    class B(A): ...
    class Pair[U, V]:
      def __init__(self, first: U, second: V):
        self.first = first
        self.second = second

    def merge[M](pair: Pair[M, M]) -> M:
      return None

    def pipe[P](arg: P) -> P:
      return None

    r4a = merge(pipe(Pair(B(), A()))) # note: same result without call to 'pipe'
    # └ TYPE B | A
    """.trimIndent())

  @Test
  fun `Nested type variables 4b`() = test("""
    class A: ...
    class B(A): ...
    class Pair[U, V]:
      def __init__(self, first: U, second: V):
        self.first = first
        self.second = second

    def merge[U](pair: Pair[U, U]) -> U:
      return None

    r4b = merge(Pair("s", 1))
    # └ TYPE Literal["s", 1]
    """.trimIndent())

  @Test
  fun `Nested type variables 4c`() = test("""
    class A: ...
    class B(A): ...
    class Pair[U, V]:
      def __init__(self, first: U, second: V):
        self.first = first
        self.second = second

    def merge2[U, V](pair1: Pair[U, V], pair2: Pair[U, V]) -> U:
      return None

    r4c = merge2(Pair(B(), B()), Pair(B(), A()))
    # └ TYPE B
    """.trimIndent())

  @Test
  fun `Generic and self`() = test("""
    class A:
        def copy[T](self: T) -> T:
            return self

    A.copy(A())
    #         └ TYPE A
    """.trimIndent())

  @Test
  fun `Deeply nested generics`() = test("""
    from typing import Literal

    def f[T](x: list[list[list[T]]]) -> T:
        ...

    res = f([[[1]]])
    #              └ TYPE Literal[1]
    """.trimIndent())

  @Test
  fun `Type var constraints vs bound`() = test("""
    def f_constrained[T: (int, str)](x: T) -> T:
        return x

    def f_bound[T: int](x: T) -> T:
        return x

    r1 = f_constrained(1)
    #└ TYPE int

    r2 = f_constrained("s")
    #└ TYPE str

    class MyInt(int): ...
    r3 = f_bound(MyInt())
    #└ TYPE MyInt

    r4 = f_constrained(MyInt())
    #└ TYPE int
    """.trimIndent())

  @Test
  fun `Handle inferred intersections 1`() = test("""
    from typing import Callable, TypeVar

    class A: ...
    class B: ...
    class C(B, A): ...

    T = TypeVar('T', bound=A)

    def func(c: Callable[[T], None])->T:
        pass

    def accepts_str(x: B) -> None:
        pass

    res: C = func(accepts_str)
    # └ TYPE C
    """.trimIndent())

  @Test
  fun `Handle inferred intersections 2`() = test("""
    from typing import Callable, TypeVar, Never, Any

    class A: ...
    class B: ...
    # class C(B, A): ... # no C given

    T = TypeVar('T', bound=A)

    def func(c: Callable[[T], None])->T:
        pass

    def accepts_str(x: B) -> None:
        pass

    res = func(accepts_str)
    # │        ^^^^^^^^^^^ WARNING Expected type '(T ≤: A) -> None', got 'def accepts_str(x: B) -> None' instead
    # └ TYPE Unknown
    """.trimIndent())

  @Test
  fun `Infer constrained type`() = test("""
    from typing import TypeVar, Generic

    class A: ...
    class B: ...
    class C(B): ...

    T = TypeVar("T", A, B, contravariant=True)
    #                      ^^^^^^^^^^^^^^^^^^ WARNING Superfluous variance since the given constraints have no subtype relation

    class Box(Generic[T]):
        def __init__(self, t: T):
            pass

    a = Box(C())
    #\ TYPE Box[B]
    """.trimIndent())

  @Test
  fun `Handle raw generic type`() = test("""
    from typing import overload
    class A: ...
    class B(A): ...
    class Box[E:A]:
        @overload
        def __init__(self): ...
        @overload
        def __init__(self, e: E | None): ...
        def __init__(self, e: E | None = None): ...

    def foo[U:Box](u:U) -> U:
        pass

    foo(Box(A()))
    foo(Box())
    b1: Box[A] = Box()
    b2: Box[B] = Box()
    """.trimIndent())

  @TestFor(issues = ["PY-86098"])
  @Test
  fun `PY-86098`() = test("""
    class A[T: object]:
        def __init__(self, value: T): ...

    a1 = A(1)
    #└ TYPE A[int]
    """.trimIndent())

  @TestFor(issues = ["PY-87890"])
  @Test
  fun `Nested csp with type parameter bound`() = test("""
    from typing import Literal

    from typing import Any, Callable

    def f[F: Callable[..., Any]]() -> Callable[[F], F]:
        return lambda x: x

    res = f()(lambda x: 1)(2)
    # └ TYPE Literal[1]
    """.trimIndent())

  @Test
  fun `Nested csp with type parameter default`() = test("""
    def f[T = str](*args: T) -> T: ...

    f(2)
    #  └ TYPE Literal[2]
    f()
    # └ TYPE str
    """.trimIndent())

  @Test
  fun `Nested csp with type parameter default Any`() = test("""
    from typing import Any

    def f[T = Any](*args: T) -> T: ...

    f(2)
    #  └ TYPE Literal[2]
    f()
    # └ TYPE Any
    """.trimIndent())

  @Test
  fun `Nested csp with type parameter constraint`() = test("""
    from typing import Callable, Any

    def f[T : (str, int)]() -> Callable[[T], T]: ...

    f()(2)
    #    └ TYPE int
    f()("s")
    #      └ TYPE str
    """.trimIndent())

  @Test
  fun `Keep unconstrained type parameters for type return`() = test("""
    from typing import Generic, TypeVar

    T = TypeVar("T", infer_variance=False)

    class Box(Generic[T]):
        ...

    def box_class() -> type[Box[T]]:
        return Box

    C = box_class()
    box_int : Box[int] = C()
    #  └ TYPE Box[int]
    """.trimIndent())

  @TestFor(issues = ["PY-89826"])
  @Test
  fun `Performance and healthy termination on nested inference variable`() = test("""
    from typing import TypeVar

    K = TypeVar("K")
    V = TypeVar("V")

    class MultiDict(dict[K, V]):
        def deepcopy(self) -> dict[K, list[V]]:
            return self.to_dict()

        def to_dict(self) -> dict[K, V]: ...
    """.trimIndent())

  @TestFor(issues = ["PY-88071"])
  @Test
  fun `Default type from nested call`() = test("""
    def h1[S=int]() -> S: ...
    def h2[T](t: T) -> T: ...
    rh2 = h2(h1())
    # └ TYPE int
    """.trimIndent())

  @TestFor(issues = ["PY-88071"])
  @Test
  fun `Default type from outer call`() = test("""
    def g1[S]() -> S: ...
    def g2[T=str](t: T) -> T: ...
    rg2 = g2(g1())
    # └ TYPE S
    """.trimIndent())

  @TestFor(issues = ["PY-88071"])
  @Test
  fun `Default type from both calls`() = test("""
    def f1[S=int]() -> S: ...
    def f2[T=str](t: T) -> T: ...
    rf2 = f2(f1())
    # └ TYPE int
    """.trimIndent())

  @TestFor(issues = ["PY-88071"])
  @Test
  fun `Default type from both calls explicit Any`() = test("""
    from typing import Any
    def f1[S=Any]() -> S: ...
    def f2[T=str](t: T) -> T: ...
    rf2 = f2(f1())
    # └ TYPE Any
    """.trimIndent())

  @TestFor(issues = ["PY-88089"])
  @Test
  fun `Keep captured type`() = test("""
    def f[S](s: S) -> S: ...
    def main[T = int](t: T) -> T:
        r = f(t)
    #   └ TYPE T
    """.trimIndent())

  @Test
  fun `outer type parameters stay bound in nested csps`() = test("""
    def identity[V](value: V) -> V: ...

    def outer[T](value: T) -> None:
        def inner[U](other: U) -> tuple[T, U]:
            direct = identity(value)
        #   └ TYPE T
            values = [identity(value)]
        #   └ TYPE list[T]
            pair = (identity(value), other)
        #   └ TYPE tuple[T, U]
            return pair
        result = inner(1)
    #   └ TYPE tuple[T, Literal[1]]
    """.trimIndent())

  @Test
  fun `class type parameters stay bound while method parameters are inferred`() = test("""
    from typing import Generic, TypeVar

    def identity[V](value: V) -> V: ...
    LegacyT = TypeVar("LegacyT")

    class LegacyBox(Generic[LegacyT]):
        def get(self) -> LegacyT: ...
        def use(self):
            value = self.get()
        #   └ TYPE LegacyT

    class Box[T]:
        def get(self) -> T: ...
        def combine[U](self, value: U) -> tuple[T, U]: ...

        def use[U](self, other: Box[int], value: U) -> None:
            direct = self.get()
        #   └ TYPE T
            values = [self.get()]
        #   └ TYPE list[T]
            pair = (self.get(), 1)
        #   └ TYPE tuple[T, Literal[1]]
            nested = identity([self.get()])
        #   └ TYPE list[T]
            combined = self.combine(self.get())
        #   └ TYPE tuple[T, T]
            method_parameter = self.combine(value)
        #   └ TYPE tuple[T, U]
            specialized_receiver = other.get()
        #   └ TYPE int

    def read[U](box: Box[list[U]]) -> list[U]:
        result = box.get()
    #   └ TYPE list[U]
        return result
    """.trimIndent())

  @Test
  fun `recursive calls and constructors reopen their type parameter scope`() = test("""
    class Box[T]:
        def __init__(self, value: T): ...

        def create_int(self):
            result = Box(1)
        #   └ TYPE Box[int]

    def recursive[T](value: T) -> T:
        result = recursive(1)
    #   └ TYPE Literal[1]
        return value
    """.trimIndent())

  @TestFor(issues = ["PY-88696"])
  @Test
  fun `Error when incorrect type in generic function`() = test("""
    def f[T](t: T) -> T: ...

    a: str = f(1)
    #        ^^^^ WARNING Expected type 'str', got 'Literal[1]' instead
    """.trimIndent())

  @TestFor(issues = ["PY-89047"])
  @Test
  fun `Empty list literal should not collapse generic unification to Any`() = test("""
    from typing import Literal

    def foo[T](_0: list[T], _1: list[T]) -> T:
        raise NotImplementedError

    foo([1], [])
    #          └ TYPE Literal[1]
    foo([], [1])
    #          └ TYPE Literal[1]
    """.trimIndent())

  @TestFor(issues = ["PY-90270"])
  @Test
  fun `Contravariant type argument unifies to the common subtype`() = test("""
    class Sink[T]:
        def put(self, t: T) -> None: ...

    def f[U](a: Sink[U], b: Sink[U]) -> U: ...

    res = f(Sink[object](), Sink[int]())
    # └ TYPE int
    """.trimIndent())

  @TestFor(issues = ["PY-89862"])
  @Test
  fun `Type inference of list literal respects expected type 1`() = test("""
    data: list[int | None] = [None] * 42 # expect no error: Expected type 'list[int | None]', got 'list[None]' instead
    """.trimIndent())

  @TestFor(issues = ["PY-90086"])
  @Test
  fun `Type inference of list literal respects expected type 2`() = test("""
    def foo(lst: list[list[int | str]]) -> None: ...
    foo([[1], ["a"]]) # expect no error
    """.trimIndent())

  @TestFor(issues = ["PY-90097"])
  @Test
  fun `Cannot assign list comprehension with enum member to a variable expecting a list of this enum`() = test("""
    from enum import Enum

    class Tile(Enum):
        EMPTY = 0
        WALL = 1

    foo: list[list[Tile]] = [[Tile.EMPTY for _ in range(5)] for _ in range(5)] # expect no error
    bar: list[Tile] = [Tile.EMPTY for _ in range(5)] # expect no error
    """.trimIndent())

  @TestFor(issues = ["PY-90463"])
  @Test
  fun `Widen list literal 'abc' when expected`() = test("""
    def f(x: list[str] | int): ...
    f(["abc"]) # expect no error
    """.trimIndent())

  @TestFor(issues = ["PY-90472"])
  @Test
  fun `Nested list-literal type is too harshly resolved to a nested list of literal element types`() = test("""
    def foo(param: list[list[int]]) -> None: ...
    foo([[0, 2, 5], [0, 1, 2], [1, 2, 1], [3, 0, 3]]) # expect no error
    """.trimIndent())

  @TestFor(issues = ["PY-88624"])
  @Test
  fun `Overloaded init self type overrides default type parameter`() = test("""
    from typing import overload

    class Class[T=list[int] | None]:
        @overload
        def __init__(self: Class[None]) -> None: ...

        @overload
        def __init__(self, x: T) -> None: ...

        def __init__(self, *args, **kwargs) -> None: ...

    Class()
    #     └ TYPE Class[None]
    Class(1)
    #      └ TYPE Class[int]
    """.trimIndent())

  @TestFor(issues = ["PY-91194"])
  @Test
  @RegistryKey("python.use.better.control.flow.type.inference", "true")
  fun `Performance of combination of overloads and control flow and csp`() = test("""
    class Solution:
        def maxProduct(self, nums: list[int]) -> int:
            result = max(nums)
    
            cur_max = 1
            cur_min = 1
    
            for x in nums:
                if x == 0:
                    cur_max = 1
                    cur_min = 1
                    continue
    
                tmp = max(cur_max * x, cur_min * x, x)
                cur_min = min(cur_max * x, cur_min * x, x)
                cur_max = tmp
    
                result = max(result, cur_max, cur_min)
    
            return result
    """.trimIndent())

  @TestFor(issues = ["PY-87976"])
  @Test
  fun `Type variable should be passed to the return type unsolved`() = test("""
    from typing import Callable, assert_type
    def f[T]() -> Callable[[T], T]: ...
    fn = f()
    fn(1)
    #   └ TYPE Literal[1]
    """.trimIndent())

  @TestFor(issues = ["PY-90463"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen list type when expected at argument`() = test("""
    def foo(_: list[int | str | None]) -> None: ...
    foo([1, "a"]) # no issue
    """.trimIndent())

  @TestFor(issues = ["PY-90463"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen list type when expected in a union at argument`() = test("""
    def f(x: list[str] | int): ...
    f(["abc"]) # no issue
    """.trimIndent())

  @TestFor(issues = ["PY-90472"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen list of list type when expected in a union at argument`() = test("""
    def foo2(param: list[list[int]]) -> None: ...
    foo2([[0, 2, 5], [0, 1, 2], [1, 2, 1], [3, 0, 3]])
    """.trimIndent())

  @TestFor(issues = ["PY-90086"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen list of list type when expected at argument`() = test("""
    def foo(_: list[list[int | str | None]]) -> None: ...
    foo([[1], ["a"]]) # no issue
    """.trimIndent())

  @TestFor(issues = ["PY-90086"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen list of set type when expected at argument`() = test("""
    def foo(_: list[set[int | str | None]]) -> None: ...
    foo([{1}, {"a"}]) # no issue
    """.trimIndent())

  @TestFor(issues = ["PY-90086"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen invalid list of set of list type when expected at argument`() = test("""
    def foo(_: list[set[list[int | str | None]]]) -> None: ...
    foo([{[1], ["a"]}]) # no issue on invalid set of lists
    """.trimIndent())

  @TestFor(issues = ["PY-90086"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen list of list type when expected at assignment`() = test("""
    lst: list[list[int | str | None]] = [[1], ["a"]] # no issue
    """.trimIndent())

  @TestFor(issues = ["PY-86374"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Keep narrowed type for covariant generic classes`() = test("""
    from typing import TypeVar, Generic, Literal
    out_T = TypeVar("out_T", covariant=True)
    class A(Generic[out_T]):
        def __init__(self, t: out_T): ...
    a1 = A(1)
    #└ TYPE A[Literal[1]]
    """.trimIndent())

  @TestFor(issues = ["PY-90366"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen list of union of list at assignment`() = test("""
    a: list[int | list[int]] = [1, [1]]  # expect no error
    """.trimIndent())

  @TestFor(issues = ["PY-90366"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Widen typed dict literal at assignment`() = test("""
    from typing import TypedDict
    class TD(TypedDict):
        a: list[int]
    t: TD = {"a": [1]}  # expect no error
    """.trimIndent())

  @TestFor(issues = ["PY-90366"])
  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Identify generic class declared with type var tuple`() = test("""
    class A[T, *Ts]:
        def __init__(self, t: T):
            self.t = t

    a = A(1)  # should infer as `A[int]`
    b: A[int] = a
    """.trimIndent())

  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `Part solution on failed csp`() = test("""
    def f1[T](a: tuple[T, str], b: T) -> T: ...
    x0 = f1((1, 2), "s")
    #│      ^^^^^^ WARNING Expected type 'tuple[Literal[1], str]' (matched generic type 'tuple[T, str]'), got 'tuple[Literal[1], Literal[2]]' instead
    #└ TYPE Unknown FIXME int | str # PY-89563
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `list of lists is not a list of tuples`() = test("""
    ok : list[tuple[int|str]] = [(1,), ("s",)]
    err : list[tuple[int|str]] = [[1], ["s"]]
    #                            ^^^^^^^^^^^^ WARNING Expected type 'list[tuple[int | str]]', got 'list[list[int] | list[str]]' instead
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `list of int or str in tuple widened`() = test("""
    x : list[tuple[int|str]] = [(1,), ("s",)] # ok
    y : tuple[list[int|str]] = ([1], ) # ok
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `list of int or str in tuple widened with classes`() = test("""
    class A: ...
    class B(A): ...
    x : list[tuple[A]] = [(B(),)] # ok
    y : tuple[list[A]] = ([B()], ) # ok
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  @TestCaseOptions(enableRegistryKeys = ["python.subtypechecks.respect.variance"])
  fun `list of int or str in tuple`() = test("""
    li : list[int] = [1]
    y  : tuple[list[int|str]] = (li, )
    #                           ^^^^^^ WARNING FIXME Expected type 'tuple[list[int | str]]', got 'tuple[list[int]]' instead # PY-89564
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  fun `Tuple in generic function`() = test("""
    def f[X](t: tuple[int, X], x: X) -> X: ...
    res : str = f((1, 2), "s")
    #           ^^^^^^^^^^^^^^ WARNING Expected type 'str', got 'Literal[2, "s"]' instead
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  fun `Tuple element expected from generic function`() = test("""
    def foo[T](t: T) -> T: ...
    res3 : tuple[int, str] = 1, foo(2)
    #                        ^^^^^^^^^ WARNING Expected type 'tuple[int, str]', got 'tuple[Literal[1], Literal[2]]' instead
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments simple`() = test("""
      def f[T](p: T = 1) -> T : return p
      res = f()
      # └ TYPE Literal[1]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments conflicts with non-default argument`() = test("""
      def f[T](p0: T, p1: T = 1) -> T : return p0
      res = f("s")
      # └ TYPE Literal["s", 1]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `multiple default function arguments conflict`() = test("""
      def f[T](p0: T = "s", p1: T = 1) -> T : return p0
      res = f()
      # └ TYPE Literal["s", 1]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default matching union member leaves T unsolved`() = test("""
      def f[T](p: T | int = 1) -> T: ...
      res = f()
      # └ TYPE Unknown
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default not matching union member solves T`() = test("""
      def f[T](p: T | str = 1) -> T: ...
      res = f()
      # └ TYPE Literal[1]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `None default not matching union member solves T`() = test("""
      def f[T = int](p: T | str = None) -> T: ...
      res = f()
      # └ TYPE None
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `None default solves T with protocol bound that accepts None`() = test("""
      from collections.abc import Hashable
      def f[T: Hashable](p: T = None) -> T: ...
      res = f()
      # └ TYPE None
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `None default solves T with union bound that contains None`() = test("""
      def f[T: int | None](p: T = None) -> T: ...
      res = f()
      # └ TYPE None
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `None default solves T with None constraint`() = test("""
      def f[T: (str, None)](p: T = None) -> T: ...
      res = f()
      # └ TYPE None
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default matching union member falls back to default type argument`() = test("""
      def f[T = int](p: T | str = "") -> T: ...
      res = f()
      # └ TYPE int
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments located in other file`() = test("""
      from mod import f
      res = f()
      # └ TYPE Literal[1]
      """.trimIndent(), "mod.py" to """
      def f[T](p: T = 1) -> T: ...
      """)

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments located in other file conflict with default type argument`() = test("""
      from mod import f
      res = f()
      # └ TYPE Literal[1]
      """.trimIndent(), "mod.py" to """
      def f[T = str](p: T = 1) -> T: ...
      """)

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments with nested T uninferrable`() = test("""
      def f[T](p: list[T] = []) -> list[T]: ...
      res = f()
      # └ TYPE list[Unknown]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments with nested T inferrable`() = test("""
      def f[T](p: list[T] = [1]) -> list[T]: ...
      res = f()
      # └ TYPE list[int]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments with nested T inferrable from default`() = test("""
      def f[T = int](p: list[T] = []) -> list[T]: ...
      res = f()
      # └ TYPE list[int]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments conflict with default type argument`() = test("""
      def f[T = str](p: T = 1) -> T: ...
      res = f()
      # └ TYPE Literal[1]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments with nested call with default argument`() = test("""
      def g[S](s: S = 1) -> S: ...
      def f[T](p: T = g()) -> T: ...
      res = f()
      # └ TYPE Literal[1]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments with callable as default`() = test("""
      from typing import Callable
      def f[T](cb: Callable[[], T] = lambda: 1) -> T: ...
      res = f()
      # └ TYPE Literal[1]
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `default function arguments located in other scope`() = test("""
      class A:
          D = "s"
          def m[T](self, p: T = D) -> T: ...
      a = A()
      res = a.m()
      # └ TYPE str
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `ellipsis default solves T`() = test("""
      def f[T = int](a: T = ...) -> T: ...
      res = f()
      # └ TYPE EllipsisType
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `ellipsis default in stub leaves T to its default`() = test("""
      from stub import f
      res = f()
      # └ TYPE str # this is debatable
      """.trimIndent(), "stub.pyi" to """
      def f[T = str](p: T = ...) -> T: ...
      """)

  @Test
  @TestFor(issues = ["PY-90274"])
  fun `ellipsis default in overload leaves T to its default`() = test("""
      from typing import overload

      @overload
      def f[T = int](a: T = ...) -> T: ...
      @overload
      def f(a: str, b: int) -> str: ...
      def f(a=None, b=0): ...

      res = f()
      # └ TYPE int # this is debatable
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  fun `tuple in generic explicit is valid`() = test("""
      from typing import Literal
      _: list[tuple[Literal[1]]] = [(1,)] # no error
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92184"])
  fun `dict literal`() = test("""
      from typing import TypedDict
      class User[T](TypedDict):
          name: str
          data: T
      
      def f(user: User[int]) : ...
      f({ "name": "Alice", "data": 30 })
      """.trimIndent())

  @Test
  @TestFor(issues = ["PY-89241"])
  fun `narrow SupportsMul to int`() = test("""
    from functools import reduce
    from operator import mul
    
    def foo() -> int:
        return reduce(mul, range(1, 10))
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-89241"])
  fun `cyclic type var binding with callable instance`() = test("""
    from typing import Callable, Protocol

    class SupportsMul[C, R](Protocol):
        def __mul__(self, other: C, /) -> R: ...

    class Mul:
        def __call__[C, R](self, a: SupportsMul[C, R], b: C) -> R: ...

    def apply[T](f: Callable[[T, T], T], x: T) -> T: ...

    def foo() -> int:
        return apply(Mul(), 1)
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91164"])
  fun `type var substitution caused soe`() = test("""
    from typing import TypeVar, Generic, TypeVarTuple, Unpack, ParamSpec, Concatenate, Callable

    WT = TypeVar('WT')
    WTT = TypeVar('WTT', bound=type)
    Ps = TypeVarTuple('Ps')
    Q = ParamSpec('Q')

    class WalkerFilterRegistry(Generic[Unpack[Ps], WT]):
        def __init__(self,
                     enter_cbs: dict[type[WT], Callable[[Unpack[Ps], WT], bool]]):
            self.enter_cbs = enter_cbs

        def instantiate(self):
            return BasicFilteredWalker[WT](  # Removing the [WT] fixes the StackOverflowError
                self._instantiate_dict(self.enter_cbs),
    #                                  ^^^^^^^^^^^^^^ WARNING Expected type 'dict[type[WT], (*Ps, WT) -> bool]' (matched generic type 'dict[WTT ≤: type, (Concatenate(*Ps, **Q)) -> bool]'), got 'dict[type[WT], (*Ps, WT) -> bool]' instead # PY-91975
            )

        def _instantiate_dict(
                self, d: dict[WTT, Callable[Concatenate[Unpack[Ps], Q], bool]]
        ) -> dict[WTT, Callable[Q, bool]]:
            ...


    class BasicFilteredWalker(WalkerFilterRegistry[WT], Generic[WT]):
        ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92408"])
  fun `use correct overload`() = test("""
    iter = iter(str())
    # └ TYPE Iterator[str]
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92408"])
  fun `LiteralString argument in constructor call inside list literal`() = test("""
    from abc import ABC
    import os.path
    from typing import LiteralString


    class AbstractStep(ABC):
        pass


    class MyStep(AbstractStep):
        def __init__(self, path: LiteralString): ...


    class Sequence(AbstractStep):
        def __init__(self, steps: list[AbstractStep] | None = None): ...

    Sequence([ MyStep(os.path.join('my', 'path')) ]) # no issues here
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-92408"])
  fun `Enum argument in constructor call inside list literal`() = test("""
    from abc import ABC
    from enum import Enum

    class EnumType(Enum):
        TYPE_A = 1
        TYPE_B = 2


    class AbstractStep(ABC):
        pass

    class MyStep(AbstractStep):
        def __init__(self, t: EnumType): ...

    class Sequence(AbstractStep):
        def __init__(self, steps: list[AbstractStep] | None = None): ...

    Sequence([MyStep(t=EnumType(1))]) # no issues here
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-94230"])
  fun `a literal in a generator passed to a generic call keeps its element types`() = test("""
    from typing import Iterable

    def g[T](x: Iterable[T]) -> list[T]: ...
    def ident[T](x: T) -> T: ...
    def make_query() -> list[tuple[str, int]]: ...

    in_tuple = g(((k, v) for k, v in make_query()))
    #└ TYPE list[tuple[str, int]]
    in_list = g(([k] for k, v in make_query()))
    #└ TYPE list[list[str]]
    with_nested_call = g(((ident(k), v) for k, v in make_query()))
    #└ TYPE list[tuple[str, int]]
    nested_generators = g(g(((k, v) for k, v in make_query())) for _ in "ab")
    #└ TYPE list[list[tuple[str, int]]]
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-94230"])
  fun `a tuple in a generator that refers to its own result in a loop does not recurse endlessly`() = test("""
    from typing import Iterable

    def g[T](x: Iterable[T]) -> list[T]: ...

    def loop(xs: list[int]):
        acc = []
        for x in xs:
            acc = g((acc, x) for _ in xs)
        return acc
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-94230"])
  fun `a tuple in a generator passed to list and sorted keeps its element types`() = test("""
    def make_query() -> list[tuple[str, int]]: ...

    as_list = list(((k, v) for k, v in make_query()))
    #└ TYPE list[tuple[str, int]]
    as_sorted = sorted(((k, v) for k, v in make_query()), key=lambda item: item[0])
    #└ TYPE list[tuple[str, int]]
    """.trimIndent())

  @Test
  @TestFor(classes = [PyCallableTypeImpl::class], issues = ["PY-89565"])
  fun `call through a Callable value solves its type variable`() = test("""
    from typing import Callable

    class A: ...

    def make[T]() -> Callable[[T], list[T]]: ...

    g = make()
    r1 = g(A())
    #└ TYPE list[A]
    """.trimIndent())

  @Test
  @TestFor(classes = [PyCallableTypeImpl::class], issues = ["PY-89565"])
  @RegistryKey("python.disable.legacy.type.var.solver", "true")
  fun `disabled legacy solver gives a call through a Callable value to the constraint solver`() = test("""
    from typing import Callable

    class A: ...

    def make[T]() -> Callable[[T], list[T]]: ...

    g = make()
    r1 = g(A())
    #└ TYPE list[A]
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-89565"])
  @RegistryKey("python.disable.legacy.type.var.solver", "true")
  fun `disabled legacy solver keeps the solution of the constraint solver`() = test("""
    class A: ...

    def f[T](x: T) -> list[T]: ...

    r1 = f(A())
    #└ TYPE list[A]
    """.trimIndent())

  @Test
  @TestFor(classes = [PyTypeInferenceCspFactory::class], issues = ["PY-89565"])
  @RegistryKey("python.disable.legacy.type.var.solver", "true")
  fun `disabled legacy solver gives no solution where the constraint solver gives none`() = test("""
    from typing import Callable

    def deco[**P, R](f: Callable[P, R]) -> Callable[P, list[R]]: ...
    def g(x: int) -> str: ...

    r1 = deco(g)
    #└ TYPE Unknown
    """.trimIndent())

  @Test
  @TestFor(classes = [PyCallableTypeImpl::class], issues = ["PY-89565"])
  @RegistryKey("python.disable.legacy.type.var.solver", "true")
  fun `disabled legacy solver gives a Callable parameter of a generic function to the constraint solver`() = test("""
    from typing import Callable

    def apply[T](f: Callable[[T], list[T]], x: T) -> None:
        r1 = f(x)
        #└ TYPE list[T]
    """.trimIndent())
}
