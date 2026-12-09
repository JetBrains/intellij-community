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

### Names

Vary these:
- a name that needs backticks, such as `in`, `fun`, or `` `my name` ``;
- the name `_`;
- a `this@label` with a nested or a qualified class name.

Check the result and the action text.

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

More issues: KTIJ-41365, KTIJ-40167.

### Comments and formatting

Vary these:
- a comment inside the changed range: between a receiver and a call, in a parenthesized receiver, and before an operand;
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

More issues: KTIJ-37930, KTIJ-40853.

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

More issues: KTIJ-41142, KTIJ-40494.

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

More issues: KTIJ-41161.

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

More issues: KTIJ-39208.

### Declaration kinds

Vary these:
- a companion block and a companion object;
- an enum entry body;
- an anonymous function and a lambda;
- a local class and an inner class;
- a value class and a data class;
- an override of a library declaration.

KTIJ-41157, intention "Convert receiver to context parameter". The intention is available on an anonymous function, and the call sites become red.

```kotlin
val anon = fun <caret>String.(): Int = length
fun useAnon() = "abc".anon()
// Expected: not available
// Actual:   val anon = context(string: String) fun(): Int = string.length
//           "abc".anon() is UNRESOLVED_REFERENCE
```

More issues: KTIJ-40484, KTIJ-41382.

### Types

Vary these:
- a type parameter;
- an explicit and an inferred type argument;
- a type alias;
- a nullable type and a function type;
- `Nothing`;
- an unsigned literal.

KTIJ-40552, intention "Evaluate compile-time expression". The value is correct, but the unsigned suffix is lost.

```kotlin
val a: UInt = 2u + 2u
// Expected: val a: UInt = 4u
// Actual:   val a: UInt = 4   // INITIALIZER_TYPE_MISMATCH
```

More issues: KTIJ-40479, KTIJ-39738.

### Java

Vary these:
- a Java caller;
- a Java overload;
- a synthetic Java property.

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

More issues: KTIJ-38076.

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

### Side effects

Vary these:
- a getter with a side effect;
- a receiver expression that a bound reference evaluates.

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

More issues: KTIJ-38076.

### Kept parts

Vary these:
- the annotations, the explicit types, and the modifiers that the result must keep or must drop;
- the visibility of a new declaration.

KTIJ-40482, intention "Convert to companion extension". The intention keeps `open` and `protected` on the new declaration, so the code is red.
The case needs `-XXLanguage:+CompanionBlocks` and `-XXLanguage:+CompanionExtensions`.

```kotlin
open class B1 { open fun <caret>hook() = 1 }
// Expected: companion fun B1.hook() = 1
// Actual:   open companion fun B1.hook() = 1   // WRONG_MODIFIER_TARGET
```

More issues: KTIJ-40822, KTIJ-40485.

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
- The result keeps all the comments and the formatting outside the changed range.
- The result has the same behavior as the original code.
- No negative case passes for a reason other than the reason in its name.
  For example, a typo in the code can make the action unavailable.

## Report the coverage

In the report to the user, list the checklist categories without a test, and give the reason for each.
Do not add a test only to make the list complete.
