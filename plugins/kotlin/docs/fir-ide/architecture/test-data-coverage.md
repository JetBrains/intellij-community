# Test data coverage

These rules apply to inspections, quick fixes, and intentions.
Most defects in these actions come from a code form that no test covers.
Plan the test cases before you write the action. Then write the action until all the cases pass.

## Plan the cases

Write a case list before the first line of code. Use these sources in this order:
1. The quality checklist of the action kind, and the [techniques of the QA team](#techniques-of-the-qa-team). Add one case for each category that applies.
   The checklists are in [Inspections](code-insights.md#quality-checklist) and [Quick Fixes](code-insights.md#quality-checklist-1).
2. The compiler test data for the same diagnostic or construct. See [Reuse the compiler test data](#reuse-the-compiler-test-data).
3. The YouTrack issues for the action. Search KTIJ for the action name. Add one regression case for each fixed issue.
4. The old test data of the same action. A case with `// IGNORE_K2` is a K2 gap.
   Make it pass, and remove the directive.
5. The test data of a similar action, for example the inverse intention.

Each case is one of these kinds:

| Kind | File | Meaning |
|---|---|---|
| Positive | `<case>.kt`, and `<case>.kt.after` when the action changes code | The action is available, and the result is correct code. An inspection without a quick fix needs only `<case>.kt`. |
| Negative | `<case>.kt` only | The action is not available. Use `PROBLEM: none`, `"false"`, or `IS_APPLICABLE: false`. |
| Broken code | `<case>.kt` | The code has a syntax or resolve error. The action does not throw. |
| Feature off | `<case>.kt` | A language feature or a compiler flag is off. The action is not available. |

A good case list has more negative cases than positive cases.
Each negative case states one reason in its name, for example `safeCallOnNullableNoWarn.kt`.

## Techniques of the QA team

The JVM Kotlin Plugin QA team finds most defects with these techniques.
The examples come from the KTIJ issues that the team reported in 2026.
Apply each technique that fits the action, to the code that the action reads and to the code that it writes.

Each example shows the code before the action, the expected result, and the actual result of the defect.
The examples are shorter than the code in the issues. Read the issue for the full case.
Some issues are about a refactoring or a code generation action. The same code forms apply to inspections, quick fixes, and intentions.

### Names

Vary these:
- a name that needs backticks, such as `in`, `fun`, or `` `my name` ``;
- the name `_`;
- a `this@label` with a nested or a qualified class name;
- a name that one new declaration takes, and that another new declaration gets as a suggestion.

Check the result and the action text.
An action that adds more than one declaration must give each one its own name.
A name validator checks only the declarations that already exist, so also compare each new name with the other new names.
Let a property keep its own name, and give a new name to the property whose name is not available.

KTIJ-41140, quick fix "Use 'my foo' as receiver". The fix drops the backticks, so the result has a syntax error.

```kotlin
class Foo { fun bar() = 1 }
fun Foo.b1() {
    context(`my foo`: Foo)
    fun local() { <caret>bar() }
}
// Expected: `my foo`.bar()
// Actual:   my foo . bar ()
```

KTIJ-41530, inspection "Incomplete destructuring declaration". The local `a` takes the name of property `a`, and the suggested name `a1` is the name of the next property.

```kotlin
value class Tri(val a: String, val a1: String, val b: String)
fun b2(t: Tri) {
    val a = ""
    (val <caret>b) = t
}
// Expected: (val b, val a2 = a, val a1) = t
// Actual:   (val b, val a1 = a, val a1) = t   // REDECLARATION
```

More issues: KTIJ-41365, KTIJ-40167.

### Comments and formatting

Vary these:
- a comment inside the changed range: between a receiver and a call, in a parenthesized receiver, and before an operand;
- a block comment and an end-of-line comment in the same place. An end-of-line comment needs a line break after it in the result;
- a comment on its own line above the first entry of a block, for example above the first branch of `when`;
- a multiline declaration;
- a trailing comma;
- the modifier order.

KTIJ-41355, quick fix "Replace the receiver with 'Fmt'". The fix deletes the comment between the receiver and the call.
The case needs `-XXLanguage:+CompanionBlocks` and `-XXLanguage:+CompanionExtensions`.

```kotlin
class Fmt { companion { fun build(block: () -> Unit) = 1 } }
fun outside(e: Fmt) {
    e /* keep me */ .<caret>build {}
}
// Expected: Fmt /* keep me */ .build {}
// Actual:   Fmt.build {}
```

KTIJ-41675, quick fix "Replace 'is' check with null check". The fix builds a new `when` from text, and `CommentSaver` restores the comments.
A comment above the first branch has no anchor in the new `when`, so it goes to the copy of the subject.

```kotlin
fun b6(a: A?) = when (a) {
    // why
    <caret>is B? -> "only null"
    else -> "other"
}
// Expected: when {
//               // why
//               a == null -> "only null"
// Actual:   when {
//               a
//                       // why
//                       == null -> "only null"
```

When an action builds its result with a shared builder, search for the other callers of the builder.
Give each caller the same comment cases.
The intention "Eliminate argument of 'when'" calls the same `generateExpressionWithoutSubject`, and it had the same defect.

More issues: KTIJ-41462, KTIJ-41487, KTIJ-41107, KTIJ-37930, KTIJ-40853.

### Call forms

Vary these:
- a safe call;
- an infix call, an operator call, and an indexed call;
- a bound and an unbound callable reference;
- a call in a dot-qualified chain;
- a recursive call;
- a call in a default value.

KTIJ-38891, quick fix "Add context parameter to enclosing function". The fix is not available for a call in a dot-qualified chain.
It is also not available for a safe call and an infix call.

```kotlin
context(l: Logger) fun String.callReceiver(): Int = length
fun caseCallInChain() {
    "hello".callReceiver().toString() // NO_CONTEXT_ARGUMENT
}
// Expected: the fix adds context(l: Logger) to caseCallInChain
// Actual:   no fix
```

More issues: KTIJ-41142, KTIJ-40494, KTIJ-41383.

### Binding

The result can bind to another declaration. Vary these:
- a shadowing local declaration;
- a member of a new receiver;
- an overload with the same signature;
- an overload that a wider type selects.

KTIJ-41037, intention "Remove explicit type specification". The call selects another overload. The code stays green, so no error shows the change.

```kotlin
fun describe(a: Any) = "any"
fun describe(s: String) = "string"
fun c4(): String { val <caret>y: Any = "s"; return describe(y) }
// Actual:   val y = "s", and describe(y) returns "string", not "any"
```

More issues: KTIJ-41161, KTIJ-41386, KTIJ-41154.

### Language features and modes

Set each language feature and compiler flag off and on.
Use each mode of a flag, for example the modes of name-based destructuring.

KTIJ-40820, intention "Convert to a full name-based destructuring form". In the `complete` mode, the intention maps the entries by position, not by name.
The case needs `-Xname-based-destructuring=complete`.

```kotlin
data class User(val name: String, val age: Int)
fun a6(u: User) { val (<caret>age, name) = u }
// Expected: (val age, val name) = u
// Actual:   (val age = name, val name = age) = u
```

More issues: KTIJ-39208, KTIJ-41457.

Apply the action to each new syntax element in the construct that it changes.
An old helper can know only the old parts of the construct, and then it loses or moves the new part.
For example, a `when` entry can have a guard, and a guard is not one of the `conditions` of the entry.

KTIJ-41608, Join Lines on two `when` entries with the same body. The merge joins only the conditions, so the guard is lost and the behavior changes.

```kotlin
fun check(x: Any): String = when (x) {
    <caret>is String if x.isEmpty() -> "e"
    is Int -> "e"
    else -> "o"
}
// Expected: is String if x.isEmpty() -> "e"; is Int -> "e"
// Actual:   is String, is Int -> "e"   // check("x") gives "e", not "o"
```

### Declaration kinds

Vary these:
- a companion block and a companion object;
- an enum entry body;
- an anonymous function and a lambda;
- a local class and an inner class;
- a value class and a data class;
- an override of a library declaration;
- a `lateinit` property;
- a `for` loop parameter;
- an expression body and a block body;
- the same kind with two spellings, for example `@JvmInline value class` and `inline value class`.

For two spellings of the same kind, search for the checks of one spelling.
For example, `isInline()` checks the modifier, and the class ID of `@JvmInline` checks the annotation.
Each check needs a case with the other spelling.

KTIJ-40791, quick fix "Create class". The check `isInline()` sees only the modifier, so the fix offers a superclass for a `@JvmInline value class`.

```kotlin
@JvmInline
value class A(val a: String) : <caret>Unknown
// Expected: no "Create class 'Unknown'", as for `inline value class A(val a: String) : Unknown`
// Actual:   "Create class 'Unknown'" is available, and the result is red: a value class can extend only interfaces
```

KTIJ-41157, intention "Convert receiver to context parameter". The intention is available on an anonymous function, and the call sites become red.

```kotlin
val anon = fun <caret>String.(): Int = length
fun useAnon() = "abc".anon()
// Expected: not available
// Actual:   val anon = context(string: String) fun(): Int = string.length
//           "abc".anon() is UNRESOLVED_REFERENCE
```

More issues: KTIJ-40484, KTIJ-41382, KTIJ-41406, KTIJ-41488, KTIJ-41111.
KTIJ-41510: "Convert to 'value class'" adds `value` to a data class, and the two modifiers are incompatible.

A declaration kind can have its own compiler rule for the part that the action removes.
For example, each parameter of the primary constructor of a data class, a value class, and an inline class must be a `val`.
For each part that the action removes, find the compiler diagnostics that require this part.
Then write one negative case for each declaration kind of these diagnostics.

KTIJ-41475, inspection "Constructor parameter is never used as a property". The inspection skipped a data class, but not a value class.

```kotlin
@JvmInline
value class Id(<caret>val v: Int) {
    init { require(v > 0) }
}
// Expected: no problem
// Actual:   "Remove 'val' from parameter" gives value class Id(v: Int)   // VALUE_CLASS_CONSTRUCTOR_NOT_FINAL_READ_ONLY_PARAMETER
```

### Types

Vary these:
- a type parameter;
- an explicit and an inferred type argument;
- a star projection, and an `out` or `in` projection;
- a type alias;
- a nullable type and a function type;
- `Nothing`;
- an unsigned literal;
- `Byte` and `Short`;
- a `vararg` parameter;
- the common supertype of two values, for example of two returned lambdas;
- an `out` type parameter of the class in a member that the action generates, also inside a type argument, for example `List<T>`;
- a type argument that the call cannot infer, and a bound that refers to the type parameter itself, for example `T : Comparable<T>`.

When the action writes the type of a new variable, render it with `withShortDenotableSupertypes`.
The type of a variable must be a supertype of its value.
`withShortDenotableSubtypes` approximates the captured type of `*` to `Nothing`.

KTIJ-41531, inspection "Incomplete destructuring declaration". The type of the new entry is the subtype approximation of a captured type.

```kotlin
value class Box<T>(val first: T, val second: T)
fun b5(b: Box<*>) {
    val (<caret>first: Any?) = b
}
// Expected: val (first: Any?, second: Any?) = b
// Actual:   val (first: Any?, second: Nothing) = b   // INITIALIZER_TYPE_MISMATCH
```

KTIJ-40552, intention "Evaluate compile-time expression". The value is correct, but the unsigned suffix is lost.

```kotlin
val a: UInt = 2u + 2u
// Expected: val a: UInt = 4u
// Actual:   val a: UInt = 4   // INITIALIZER_TYPE_MISMATCH
```

A parameter of a generated member puts the type in an `in` position.
A parameter type with an `out` type parameter needs `@UnsafeVariance` on each use of the type parameter.
`@UnsafeVariance` on the whole type, as in `@UnsafeVariance List<T>`, does not cover the nested `T`.

KTIJ-41013, intention "Generate 'copy' function". The parameters of `copy` use the `out` type parameter, so the code is red.

```kotlin
<caret>value class Box<out T : Any>(val first: T, val items: List<T>)
// Expected: fun copy(first: @UnsafeVariance T = this.first, items: List<@UnsafeVariance T> = this.items): Box<T>
// Actual:   fun copy(first: T = this.first, items: List<T> = this.items): Box<T>
//           Type parameter 'T' is declared as 'out' but occurs in 'in' position
```

When the call cannot infer a type argument, the type of the parameter in the call is an error type or the type parameter itself.
Then compare the argument with the bounds of the type parameter. Substitute the argument type into a bound that refers to the type parameter.

KTIJ-41515, quick fix "Add name to argument". The fix compares `String` with the type `T` of the context parameter, and offers nothing.

```kotlin
context(t: T) fun <T> gen() where T : CharSequence, T : Comparable<T> {}
fun test() { gen(<caret>"") }
// Expected: gen(t = "")
// Actual:   no "Add name to argument"
```

More issues: KTIJ-40479, KTIJ-39738, KTIJ-41461, KTIJ-41090, KTIJ-41194, KTIJ-41141.

### Compiler rules that the action repeats

An action can decide its availability with a copy of a compiler rule, for example the rule for `==` on two types.
A partial copy of the rule makes the action available for red code, or hides it for green code.
Read the rule in the compiler, and port all of its parts.
Then use the same operand pairs as the compiler test data of that rule. Vary these:
- a type parameter with no bound, with one bound, and with two bounds;
- the same generic class with other type arguments;
- two unrelated final classes, and a final class with an interface;
- a nullable operand.

Each case needs a test in both directions: the action is available, and the action is not available.
A fix of one case does not prove the other cases.
KTIJ-41471 added the check for two unrelated value classes, but no case with a type parameter or type arguments.

KTIJ-41532 and KTIJ-41533, quick fix "Replace '===' with '=='".
The fix compared the types with their type arguments, and it accepted each type that is not a class.
The compiler (RULES1 in `FirEqualityCompatibilityChecker`) uses the upper bounds and replaces the type arguments with `*`.

```kotlin
@JvmInline value class Box<T>(val t: T)
fun b1(a: Box<Int>, b: Box<String>) = a === b
// Expected: "Replace '===' with '=='"
// Actual:   the fix is not available

@JvmInline value class Holder(val value: String)
fun <T : CharSequence> b2(t: T, h: Holder) = t === h
// Expected: the fix is not available
// Actual:   t == h   // EQUALITY_NOT_APPLICABLE
```

### Checks that the action removes

An action can remove a check that the result makes redundant, for example a `null` check of a parameter that becomes non-null.
The compiler reports such a check with a warning, for example `USELESS_ELVIS` or `SENSELESS_NULL_IN_WHEN`.
Make a list of all the forms of the check. Then write one case for each form, and one case for each removal with a comment in it.
Vary these:
- each form of the check: `== null`, `!= null`, `?.`, `?:`, `as?`, and a `null` condition of `when`;
- the `when` subject as an expression, and as a `val` subject variable;
- a value that can still be `null`: a Java platform type, a type parameter, and a nullable return type;
- a comment in the removed part, for each form.

Use an Analysis API helper for nullability, for example `KaType.isNullable`.
`isMarkedNullable` is `false` for a platform type, so the action removes a check that the result still needs.
A fix of one form does not prove the other forms.
KTIJ-41463 kept the comments in a removed safe call, but not in a removed elvis or a removed cast.

KTIJ-41521 and KTIJ-41522, quick fix "Add 'equals(other: C)' and call it from 'equals(Any?)'".
The fix removed an elvis on a platform type, lost a comment in a removed elvis, and kept a `null ->` branch of `when`.

```kotlin
val p = other?.f?.parent ?: return false   // File.getParent() can return null
// Expected: val p = other.f.parent ?: return false
// Actual:   val p = other.f.parent         // equals gives a different result

val ov = other?.v /* keep */ ?: return false
// Expected: val ov = other.v /* keep */
// Actual:   val ov = other.v

when (val ov = other?.v) { null -> false; else -> v == ov }
// Expected: when (val ov = other.v) { else -> v == ov }
// Actual:   the null branch stays   // SENSELESS_NULL_IN_WHEN
```

### Actions with the same result

Two providers can offer the same change at one caret: a compiler quick fix, an inspection fix, and an intention.
The Alt+Enter menu merges two items only when they have the same class and the same text (`IntentionActionWithTextCaching.equals`).
Two items with different text and the same result look like two different changes to the user.
Look for these sources of a duplicate:
- a migration inspection or an inspection with the level `INFORMATION` next to a compiler diagnostic of the same problem;
- an inspection fix next to an intention for the same element;
- two inspections that report the same element, for example one based on a diagnostic and one intention-like.

For each pair, write one quick fix test with all the providers on, and the full action list at the caret:
`// K2_TOOL:` for each inspection, `// KEEP_ACTIONS_LIST_ORDER`, and `// K2_ACTIONS_LIST:`.
The list must show the change once. Without such a test, a new provider adds a duplicate item, and no test fails.

Remove a duplicate in one of these ways:
- Give both providers the same fix class with the same text, for example `LocalQuickFix.from(<intention>)` in the inspection.
- Skip the weaker provider on the fly where the other one covers the element, and keep it for a batch run.

Before you share a fix, run each fix on the same inputs and compare the results.
Name each changed expectation of an existing test in the report.

KTIJ-41630, value class without an explicit `inline`.
The compiler quick fix "Add 'inline' modifier" and the fix "Add explicit 'inline' modifier" of `ImplicitInlineValueClassMigration` made the same change.
The same check found three more pairs: "Add interpolation prefix" and the intention "Convert to multi-dollar string",
"Remove redundant interpolation prefix" and "Remove multi-dollar prefix", and the `@JvmInline` replacement of two inspections.

```kotlin
// LANGUAGE_VERSION: 2.5
value class Color(val rgb: Int)   // INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
// Expected: Alt+Enter shows "Add 'inline' modifier" once
// Actual:   "Add 'inline' modifier" and "Add explicit 'inline' modifier"

fun f() = $$"abc"                 // REDUNDANT_INTERPOLATION_PREFIX
// Expected: one item that removes the prefix
// Actual:   "Remove redundant interpolation prefix" and "Remove multi-dollar prefix"
```

### Java

Vary these:
- a Java caller;
- a Java overload;
- a synthetic Java property;
- a Java generic type and a Java collection type;
- a Java lambda for a Kotlin `fun interface`;
- a Java inspection on a Kotlin declaration.

KTIJ-41165, intention "Convert context parameter to receiver". The intention changes the Kotlin signature, and the Java caller stays unchanged.

```kotlin
// b.kt
context(<caret>a: Alpha, b: Beta)
fun b9(): String = "b9($a,$b)"
// Actual: context(b: Beta) fun Alpha.b9()
```

```java
// Expected: BKt.b9(new Beta(), new Alpha());
// Actual:   the call stays, and javac fails with "Expected no arguments but found 2"
BKt.b9(new Alpha(), new Beta());
```

More issues: KTIJ-38076, KTIJ-41495, KTIJ-41496, KTIJ-41407, KTIJ-41025.

### Location

Apply the action to Kotlin code in these places:
- a Java string with injected Kotlin;
- a KDoc code block;
- a debugger expression;
- a Gradle build script.

KTIJ-41409, intention "Split property declaration". In a KDoc code block, the intention throws an exception and makes no change.

````kotlin
/**
 * ```kotlin
 * fun sample(a: Int) { <caret>val v = a + 1 }
 * ```
 */
fun b3() = Unit
// Expected: val v: Int, then v = a + 1
// Actual:   no change, and "Assertion failed: KDocSection"
````

More issues: KTIJ-41410.

### Fix All

Apply the fix to all the problems in a file. Check that one problem gets one fix, also with two diagnostics.

KTIJ-40830, "Fix all 'Redundant underscore entry in name-based destructuring' problems in file".
Each fix acts as if it is the only fix, so Fix All removes all the entries.
The case needs `-Xname-based-destructuring=only-syntax`.

```kotlin
(val _ = a, val _ = b) = Plain("", 1)
// One fix gives (val _ = b) = Plain("", 1). After it, the inspection does not report the last `_`.
// Expected: (val _ = b) = Plain("", 1)
// Actual:   () = Plain("", 1)   // syntax error
```

More issues: KTIJ-40748.

### Batch mode

The inspection results view applies a fix on the EDT, for example in Run Code Migrations and Run Inspection by Name.
`LocalQuickFixWrapper.applyFix` calls `ModCommandQuickFix.perform` there, and analysis on the EDT throws `ProhibitedAnalysisException`.
The editor applies the same fix in the background, so a generated quick fix test passes.
Code Cleanup also applies the fix in the background.

Find the analysis that the fix does when it runs, for example a search for the `expect` and `actual` declarations.
Move it to the creation of the fix, and keep the result in smart pointers.
A generated test cannot catch this defect. Write one hand-written test that builds the problem in a read action
and calls `perform` on the EDT, as `ImplicitInlineValueClassMigrationBatchFixTest` does.

KTIJ-41630, Run Code Migrations on a value class without an explicit `inline`.
The fix found the linked `expect` and `actual` classes with analysis on the EDT. The fix threw, and changed only the JVM class.

```kotlin
// common: expect value class Color(val rgb: Int)
// jvm:    actual value class Color(val rgb: Int)
// Expected: Run Code Migrations adds `inline` to both classes
// Actual:   ProhibitedAnalysisException "Called in the EDT thread", and the classes stay unchanged
```

### Side effects

Vary these:
- a getter with a side effect;
- a receiver expression that a bound reference evaluates;
- an expression that can throw, for example `l[0]`.

KTIJ-40829, quick fix "Remove redundant underscore entry". The fix removes a getter call, and an override of the getter has a side effect.
The case needs `-Xname-based-destructuring=only-syntax`.

```kotlin
interface Named { val title: String; val n: Int }
var log = ""
class Impl : Named {
    override val title: String get() { log += "T"; return "" }
    override val n = 1
}
fun b1(x: Named): String { (val <caret>_ = title, val n) = x; return "$log$n" }
// Actual: (val n) = x, and b1(Impl()) returns "1", not "T1"
```

More issues: KTIJ-38076, KTIJ-41384, KTIJ-41009.

### Kept parts

Vary these:
- the annotations, the explicit types, and the modifiers that the result must keep or must drop;
- the visibility of a new declaration;
- a private member that the result reads from another place;
- a member that the result drops, and a use of this member in the same file;
- an annotation that the new kind of the declaration does not allow, and an opt-in marker that only this annotation needs.

KTIJ-40482, intention "Convert to companion extension". The intention keeps `open` and `protected` on the new declaration, so the code is red.
The case needs `-XXLanguage:+CompanionBlocks` and `-XXLanguage:+CompanionExtensions`.

```kotlin
open class B1 { open fun <caret>hook() = 1 }
// Expected: companion fun B1.hook() = 1
// Actual:   open companion fun B1.hook() = 1   // WRONG_MODIFIER_TARGET
```

Before the action drops a member as redundant, search the file for its uses.
A private `componentN` is not redundant when a destructuring declaration in the class uses it.

KTIJ-41583, inspection "Data class can be converted to value class". The conversion drops the private `component2`.
Then the destructuring declaration in the class becomes red.

```kotlin
<caret>data class Session(val user: String, private val token: String) {
    fun both(): String { val [u, t] = this; return u + t }
}
// Expected: value class Session(...) { ...; operator fun component1() = user; private operator fun component2() = token }
// Actual:   only component1 is generated   // Destructuring of type 'Session' requires operator function 'component2()'
```

When the action changes the kind of a declaration, check each annotation for the new kind.

KTIJ-41576, inspection "Data class can be converted to value class". The conversion keeps `@WillBecomeValue`, and a value class cannot have it.

```kotlin
@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
<caret>data class Rgb(val r: Int, val g: Int, val b: Int)
// Expected: value class Rgb(val r: Int, val g: Int, val b: Int)
// Actual:   @OptIn(ExperimentalValueClassesApi::class) @WillBecomeValue value class Rgb(...)
//           '@WillBecomeValue' is not applicable to a value class
```

More issues: KTIJ-40822, KTIJ-40485, KTIJ-41488, KTIJ-41072.

### Annotations that the target already has

An action that adds an annotation must check the annotations of the target first.
Most annotations are not repeatable, for example `@OptIn`, `@Throws`, `@Suppress`, `@Target` and `@SubclassOptInRequired`.
A second entry makes the code red. The correct result adds the new argument to the entry that is already there.

Vary these:
- the same annotation with other arguments, for example `@OptIn(A::class)` when the action adds `B::class`;
- the same annotation that already has the new argument;
- the annotation with a qualified name, for example `@kotlin.OptIn(A::class)`;
- the annotation through an import alias, for example `import kotlin.OptIn as Opt` and `@Opt(A::class)`;
- each form of the existing argument: positional, a named array literal `markerClass = [A::class]`,
  a named single value `markerClass = A::class`, and a named spread `markerClass = *arrayOf(A::class)`;
- each target of the action, for example each class of a hierarchy or each `expect` and `actual` declaration;
- the annotation on the primary constructor, with and without the `constructor` keyword;
- the file annotation, for example `@file:OptIn(A::class)`.

Check that the result keeps the other arguments, the qualified name, and the order of the entries.

KTIJ-41511, quick fix "Add '@WillBecomeValue' annotation". The fix adds `@OptIn` with `searchForExistingEntry = false`, so the superclass gets a second `@OptIn`.

```kotlin
@OptIn(ExperimentalStdlibApi::class)
abstract class Base

@OptIn(ExperimentalValueClassesApi::class)
@WillBecomeValue
class Child(val amount: Long) : <caret>Base()
// Expected: @WillBecomeValue @OptIn(ExperimentalStdlibApi::class, ExperimentalValueClassesApi::class) abstract class Base
// Actual:   @OptIn(ExperimentalValueClassesApi::class) @WillBecomeValue @OptIn(ExperimentalStdlibApi::class) abstract class Base
//           This annotation is not repeatable
```

In the code of the action, look for `addAnnotation(..., searchForExistingEntry = false)` and for the text `"@OptIn("`.
Each one needs a case with the annotation already on the target.

A positional argument cannot follow a named argument.
When the existing entry has a named argument, the new value goes into its array.

KTIJ-41578, quick fixes "Opt in" and "Add '@WillBecomeValue' annotation". The fixes add a positional argument after `markerClass = [...]`.

```kotlin
@OptIn(markerClass = [ExperimentalStdlibApi::class])
fun useBoth(): String = 255.toHexString() + <caret>myApiCall()
// Expected: @OptIn(markerClass = [ExperimentalStdlibApi::class, MyApi::class])
// Actual:   @OptIn(markerClass = [ExperimentalStdlibApi::class], MyApi::class)   // Too many arguments
```

KTIJ-41577, quick fix "Add '@WillBecomeValue' annotation". The lookup of the existing `@OptIn` did not accept the import alias, so the fix added a second entry.
The shared `findAnnotation` in `AnnotationModificationUtils.kt` now accepts an import alias.

### Annotation and modifier forms

The parser accepts more forms of a modifier list than the usual `@A public value class`.
A shared PSI helper can expect the usual form, and then each action that calls it fails on the other forms.
Vary these:
- an annotation group `@[A]` with one entry, and `@[A B]` with two entries;
- an annotation between two keywords, for example `value @A class`;
- an annotation before all keywords, and after all keywords;
- a qualified name, and a use-site target, for example `@param:A`;
- a comment between the entries;
- a comment between a keyword and an annotation, for example `value /* c */ @A class`.

When the action deletes an annotation entry, use `deleteAnnotationEntry` from `KotlinPsiModificationUtils.kt`.
`KtAnnotationEntry.delete()` leaves `@[]` from a group with one entry, and `@[]` is a syntax error.
Then search for each `delete()` of an annotation entry in the same area. Each one needs a case with `@[A]`.

KTIJ-41528, quick fix "Replace with 'inline value'". The fix deleted the `@JvmInline` entry, and the group stayed.
The other value class actions that delete `@JvmInline`, `@WillBecomeValue` or `@OptIn` had the same defect.

```kotlin
@[JvmInline]
<caret>inline class Br(val value: Int)
// Expected: inline value class Br(val value: Int)
// Actual:   @[] inline value class Br(val value: Int)   // Syntax error: Expecting a list of annotations
```

KTIJ-41529, quick fix "Add 'inline' modifier". `addModifier` in `KtPsiMutationServiceImpl.kt` put the new keyword after the last annotation.
That is correct only when no keyword follows the annotation.

```kotlin
<caret>value @Suppress("unused") class Score(val points: Int)
// Expected: inline value @Suppress("unused") class Score(val points: Int)
// Actual:   value @Suppress("unused") inline class Score(val points: Int)
```

KTIJ-41707, the same quick fix. A comment between the keyword and the annotation had the same defect.

```kotlin
<caret>value /* c */ @Suppress("c") class Cm(val points: Int)
// Expected: inline value /* c */ @Suppress("c") class Cm(val points: Int)
// Actual:   value /* c */ inline @Suppress("c") class Cm(val points: Int)
```

### Imports and typing

Vary these:
- a missing import;
- an import alias;
- code that the user types step by step.

KTIJ-40746, quick fix "Replace with '@JvmName'". The fix does not use the import alias, so the new annotation does not resolve.

```kotlin
import kotlin.jvm.JvmName as Jn

@JvmExposeBoxed("noSiblingJvm")
fun noSibling(a: Int): Int = a
// Expected: @Jn("noSiblingJvm")
// Actual:   @JvmName("noSiblingJvm")   // UNRESOLVED_REFERENCE
```

More issues: KTIJ-39580, KTIJ-41370.

### Hierarchy

Apply the action to a declaration that has a base declaration or overrides. Vary these:
- an override of an interface function and of an abstract function;
- an `open` override with an override in a subclass;
- the answer to the question about the base declarations.

Check that each class still implements its base declarations, and that each `override` stays correct.

KTIJ-41497, intention "Convert parameter to receiver", with the answer "No" for the base declarations.
The intention removes `override`, and the class stops implementing the interface. No warning shows.

```kotlin
interface Shape { fun scale(factor: Int): Int }
class Square(val side: Int) : Shape {
    override fun scale(factor: Int): Int = side * factor
}
// Expected: a conflict, or a result that compiles
// Actual:   fun Int.scale(): Int = side * this, and Square does not implement scale(factor: Int)
```

More issues: KTIJ-41490, KTIJ-41491, KTIJ-41492, KTIJ-41110.

### Expect and actual declarations

An action that changes an `expect` declaration must also change each `actual` declaration, because each platform compilation checks it.
Vary the form of the `actual` declaration:
- an `actual` class;
- an `actual typealias` to a class in the project sources, and the superclasses of that class;
- an `actual typealias` to a class that the action cannot change, for example a library class or an `open` class;
- an `actual typealias` to a class that already has the change.

Check each platform file in the result, not only the common file.

KTIJ-41509, quick fix "Add '@WillBecomeValue' annotation". The fix marks the `expect` class, but not the class behind the `actual typealias`.

```kotlin
// common
expect abstract class Base()
@OptIn(ExperimentalValueClassesApi::class) @WillBecomeValue
class Child(val v: Int) : <caret>Base()
// jvm
abstract class JvmBase
actual typealias Base = JvmBase
// Expected: JvmBase gets @WillBecomeValue and @OptIn, or the fix is not available
// Actual:   only the expect class changes, and the JVM compilation still fails
```

Write the case as a multi-module test in `multiModuleQuickFix`, with a directory for each module.
The `COMPILER_ARGUMENTS` directive of the file with `<caret>` applies to one module only.
When each module needs a compiler argument, for example `-XXLanguage:+FullValueClasses`, describe the modules in `dependencies.txt`:

```text
MODULE common { platform=[JVM, JS, Native]; root=common; additionalCompilerArgs=-Xexpect-actual-classes -XXLanguage:+FullValueClasses }
MODULE jvm { platform=[JVM]; root=jvm; additionalCompilerArgs=-Xexpect-actual-classes -XXLanguage:+FullValueClasses }

jvm -> common { kind=DEPENDS_ON }

common -> STDLIB_COMMON, KOTLIN_SDK { kind=DEPENDENCY }
jvm -> STDLIB_JVM, MOCK_JDK { kind=DEPENDENCY }
```

The `platform` list of the common module decides the platform rules of the common code.
A common module without a JVM target, for example `platform=[JS, Native]`, ignores `@JvmInline` (KT-90517).
Write one case with and one case without a JVM target, for each action that reads a platform annotation.
See the cases of KTIJ-40791 in `multiModuleQuickFix/inlineValueClass`.

### Indirect usages

A usage can call a declaration without its name. Vary these:
- a constructor call through a type alias;
- an enum entry without arguments;
- a `this(...)` or `super(...)` delegation call, and a superclass constructor call in the class header;
- an operator convention: an index, a `for` loop, a destructuring declaration, `+`, and `invoke`.

KTIJ-41377, inspection "The opt-in annotation is redundant". The superclass constructor call in the class header needs the opt-in.
The quick fix removes `@OptIn`, and the code becomes red.

```kotlin
@RequiresOptIn annotation class MyAnno
open class Foo @MyAnno constructor()
class B2 @OptIn(MyAnno::class) constructor() : Foo()
// Expected: no warning
// Actual:   the warning, and after the fix OPT_IN_USAGE_ERROR on Foo()
```

More issues: KTIJ-41143, KTIJ-41106, KTIJ-41494, KTIJ-41493, KTIJ-41380, KTIJ-41381.

### Implicit receivers

Put the code in a scope with an implicit receiver. Vary these:
- a `with` block inside another `with` block, with receivers of different types;
- a lambda with a receiver, such as `run`;
- a call site where the nearest `this` has another type.

Check each `this` and each implicit receiver in the result. A result can need `this@label`.

KTIJ-41164, intention "Convert context parameter to receiver". The intention writes `this.` at the call site, and the nearest `this` is an `Int`.

```kotlin
context(<caret>c1: String, c2: Int)
fun b8(p: Double): String = "b8($c1,$c2,$p)"
fun b8User(): String = with("baz") { with(1) { b8(2.0) } }
// Actual: with(1) { this.b8(2.0) }   // UNRESOLVED_REFERENCE_WRONG_RECEIVER
```

More issues: KTIJ-41155, KTIJ-41179, KTIJ-41375, KTIJ-41195, KTIJ-41468, KTIJ-41379.

### Tokens that the parser needs

When the action removes a `;`, a newline, or parentheses, check that the code has the same parse without them.

KTIJ-41387, inspection "Redundant semicolon". Without the `;`, the parser reads `companion` as a modifier of the next declaration.
The case needs `-Xcompanion-blocks-and-extensions`.

```kotlin
class Shelf {
    private class Item;
    companion { fun make(): Any = Item() }
}
// Expected: the `;` is not reported
// Actual:   the fix removes the `;`, and the code gets "Modifier 'companion' is not applicable to 'constructor'"
```

When the action joins or splits lines, use a neighbour element that spans several lines.
A check that walks over siblings until a line break stops inside such an element.

KTIJ-41607, Join Lines after a `when` entry with a multi-line body. The handler does not see the entry, and the default join removes the separator.

```kotlin
when (x) {
    1 -> listOf("a")
        .first() + "b"<caret>
    else -> "c"
}
// Expected: .first() + "b"; else -> "c"
// Actual:   .first() + "b"else -> "c"   // At least one leading whitespace is required
```

### Result check

Apply the highlighting to the result, not only the compiler. Vary these:
- code that the result makes redundant, such as a null check or a lambda arrow;
- a class that already has the member that the action adds.

Check that the result gets no new warning, and that the action adds no second copy of a member.

KTIJ-41346, intention "Add 'equals(other: C)' and call it from 'equals(Any?)'". The null check stays, and the result gets a new warning.
The case needs `-XXLanguage:+CustomEqualsInValueClasses`.

```kotlin
@JvmInline value class NullCheck(val v: Int) {
    override fun <caret>equals(other: Any?): Boolean {
        if (other == null) return false
        if (other !is NullCheck) return false
        return v == other.v
    }
}
// Expected: fun equals(other: NullCheck): Boolean { return v == other.v }
// Actual:   the null check stays in equals(other: NullCheck), with "Condition is always 'false'"
```

More issues: KTIJ-41463, KTIJ-41127, KTIJ-41344.

### Frameworks and compiler plugins

Apply the action to framework code. Vary these:
- a JPA entity, a `@MappedSuperclass`, and a Spring bean;
- the members that a compiler plugin generates, for example with Lombok;
- an annotation with the same short name from another package, and a type alias of a framework annotation.

KTIJ-41203, inspection "Property is never used" with the Kotlin Lombok plugin. The generated `equals()` reads the property.
After Safe Delete, the behavior of `equals()` changes.

```kotlin
@EqualsAndHashCode
class Key(private val <caret>key: String)
// Expected: no warning
// Actual:   the warning, and after Safe Delete Key("a") == Key("b") is true
```

More issues: KTIJ-41256, KTIJ-41259, KTIJ-41260, KTIJ-41257.

### Build files

A quick fix can change a Gradle or a Maven build file. Vary these:
- a Kotlin JVM and a Kotlin Multiplatform project;
- a version from a parent POM or from a version catalog;
- a dependency scope, such as `runtimeOnly`;
- a compiler argument with a value.

Check that the build file is correct, and that the build or the sync passes.

KTIJ-41071, quick fix "Configure arguments for the feature: name based destructuring". The fix writes the list of the modes, not one mode.

```kotlin
value class UserX(val firstName: String, val lastName: String)
fun l1(ux: UserX) { (<caret>val firstName, val lastName) = ux }
// Expected: "-Xname-based-destructuring=only-syntax" in build.gradle.kts
// Actual:   "-Xname-based-destructuring={only-syntax|name-mismatch|complete}", and the build fails
```

More issues: KTIJ-41058, KTIJ-41252, KTIJ-41200.

### KDoc

When the action changes a declaration, check its KDoc. Vary these:
- the `@param` and `@receiver` tags;
- a KDoc link to the changed declaration;
- an import that only a KDoc link uses.

KTIJ-41166, intention "Convert context parameter to receiver". The intention writes an incorrect tag.

```kotlin
/** @param c the text */
context(<caret>c: String)
fun b10(): Int = c.length
// Expected: @receiver the text
// Actual:   @param this@b10 the text
```

More issues: KTIJ-41277.

## Reuse the compiler test data

The Kotlin compiler has tests for every diagnostic in [JetBrains/kotlin](https://github.com/JetBrains/kotlin).
These tests show the code forms where the compiler reports the diagnostic, and the forms where it does not.
Use them for a quick fix, for a diagnostic-based inspection, and for an inspection or an intention that is close to a diagnostic.
Both projects use the Apache 2.0 license.

### Get the test data

Use a local checkout of JetBrains/kotlin next to this repository, at `../kotlin` from the repository root.
Run `git -C ../kotlin pull` first if the checkout is older than the compiler version of the plugin.

If there is no local checkout, make a sparse clone outside this repository. It takes about 15 seconds and 180 MB:

```shell
git clone -q --depth 1 --filter=blob:none --sparse https://github.com/JetBrains/kotlin.git /tmp/kotlin-compiler-testdata
git -C /tmp/kotlin-compiler-testdata sparse-checkout set --no-cone \
  'compiler/testData/diagnostics/' 'compiler/fir/analysis-tests/legacy-fir-tests/testData/' 'analysis/analysis-api/testData/'
```

To read one known file, use `https://raw.githubusercontent.com/JetBrains/kotlin/master/<path>`.

Find the files that report a diagnostic. Run the command from the `community` directory:

```shell
./tools/rg.cmd -l '<!UNNECESSARY_SAFE_CALL[!:(,]' \
  ../../kotlin/compiler/testData/diagnostics ../../kotlin/compiler/fir/analysis-tests/legacy-fir-tests/testData
```

The directory of a checker also holds tests without the diagnostic, for example `compiler/testData/diagnostics/tests/crv/`.
Read these files too. They are the negative cases.

### Read the compiler format

| Compiler test data | Meaning |
|---|---|
| `<!NAME!>code<!>` | The compiler reports `NAME` on `code`. |
| `<!NAME("arg")!>code<!>` | The same, with the diagnostic arguments. |
| `<!NAME1, NAME2!>code<!>` | Two diagnostics on one range. |
| Code without markup | The compiler reports nothing. This is a negative case. |
| `// LANGUAGE: +Feature` or `-Feature` | A language feature on or off. |
| `// FILE: A.java` | The start of one more file in a multi-file test. |
| `// WITH_STDLIB` | The standard library is on the classpath. |
| `// RUN_PIPELINE_TILL`, `// ISSUE`, `// FIR_IDENTICAL` | Compiler test settings. |
| `/* GENERATED_FIR_TAGS: ... */` | The construct kinds in the file, for example `safeCall`, `callableReference`, `whenWithSubject`. |
| `<case>.fir.kt` | The K2 result, when it differs from `<case>.kt`. |
| `<case>.ll.kt`, `<case>.latestLV.kt` | The result in the Analysis API or with the latest language version. |

Use the `.fir.kt` file when it exists. The IDE uses K2.

Use `GENERATED_FIR_TAGS` as a coverage checklist.
Collect the tags of all the files for the diagnostic.
Add an IDE case for each tag that changes the PSI that the action edits.

### Convert a case

Do not copy a compiler file as it is. A compiler file has many diagnostics, and an IDE test checks one caret.
For each case:
1. Take the smallest part of the code that keeps the case. Keep the declarations that it needs.
2. Remove all the `<!...!>` and `<!>` markup.
3. Put `<caret>` inside the range of the diagnostic.
4. Convert the directives with the table below.
5. Name the file for the case, not for the compiler file. Write the compiler path in a comment only if it helps the reader.
6. Run the test, and write the `.after` file. Check that the result compiles.

| Compiler | IDE |
|---|---|
| `// LANGUAGE: +Feature` | `// COMPILER_ARGUMENTS: -XXLanguage:+Feature` |
| `// WITH_STDLIB` | `// WITH_STDLIB` |
| `// FILE: A.java` and `// FILE: B.kt` | A multi-file test, or a Java file next to the test |
| Other errors in the code | `// K2_ERROR:` lines, or remove the code |
| `// RUN_PIPELINE_TILL`, `// ISSUE`, `GENERATED_FIR_TAGS` | Remove |

The compiler test data can have no case for a form, for example an expression body.
Then take the case from the issue or from a related form, and say in the report to the user that the compiler test data has no such case.

A compiler case can be wrong for the IDE action. The diagnostic can be correct, but the fix can make it worse.
Then make it a negative case, or leave it out and give the reason in the report to the user.

## Review the test data

The test accepts the current behavior, also a wrong one.
Read each `.after` file as a reviewer.
- The result compiles, or the `K2_AFTER_ERROR` lines name each error.
  Do not use `// DISABLE_K2_ERRORS` in a new case. The directive hides the errors that the action adds, for example a second `@OptIn`.
  Write the `K2_ERROR` and `K2_AFTER_ERROR` lines that the test reports.
- The result keeps all the comments and the formatting outside the changed range.
- The result has the same behavior as the original code.
- No negative case passes for a reason other than the reason in its name.
  For example, a typo in the code can make the action unavailable.
- A new positive case that passes on the first run can check nothing.
  Change the expected result on purpose, and check that the test fails. Then restore the expected result.
- The case does not depend on the JDK or the library version.
  For example, `StringBuilder` implements `Comparable` only from JDK 11. Use a class of the test file instead.
- The test checks the errors of the result. Run it before you trust a fix that looks correct.
  In KTIJ-41013, the error check found that `@UnsafeVariance List<T>` does not cover the nested `T`.

## Report the coverage

In the report to the user, list the checklist categories without a test, and give the reason for each.
Do not add a test only to make the list complete.
