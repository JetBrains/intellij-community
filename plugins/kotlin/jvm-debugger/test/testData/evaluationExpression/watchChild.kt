// SHOW_KOTLIN_VARIABLES

class KBox(val slow: String)

class KHolder(val box: KBox)

fun foo(f: () -> Unit) = f()

fun main() {
    val captured = KBox("boxed")
    val any: Any = captured
    val nullable: KBox? = captured
    val holder: KHolder? = KHolder(captured)
    val ints = intArrayOf(1)
    val strings = arrayOf("str")
    val nested = arrayOf(intArrayOf(2))
    val x: Any = intArrayOf(3)
    foo {
        //Breakpoint!
        listOf(captured, any, nullable, holder, ints, strings, nested, x).size
    }
}

// A child of a Kotlin watch is named on the watch text in parentheses, cast to the runtime type of the watch value (LSP-2553).
// VARIABLE_PATH: {captured}.slow
// EVAL_EXPRESSION: ((captured) as KBox).slow
// EVAL_RESULT: boxed

// VARIABLE_PATH: {any as KBox}.slow
// EVAL_EXPRESSION: ((any as KBox) as KBox).slow
// EVAL_RESULT: boxed

// VARIABLE_PATH: {nullable!!}.slow
// EVAL_EXPRESSION: ((nullable!!) as KBox).slow
// EVAL_RESULT: boxed

// A nullable watch value has no name for its children: `(holder?.box).slow` does not compile without the cast.
// VARIABLE_PATH: {holder?.box}.slow
// EVAL_EXPRESSION: <none>
// EVAL_RESULT: <none>

// A Java array cast type is rendered as a Kotlin array type.
// VARIABLE_PATH: {ints}.0
// EVAL_EXPRESSION: ((ints) as IntArray)[0]
// EVAL_RESULT: 1

// VARIABLE_PATH: {strings}.0
// EVAL_EXPRESSION: ((strings) as Array<java.lang.String>)[0]
// EVAL_RESULT: str

// VARIABLE_PATH: {nested}.0.0
// EVAL_EXPRESSION: ((nested) as Array<IntArray>)[0][0]
// EVAL_RESULT: 2

// A local whose declared type is not its runtime type.
// VARIABLE_PATH: x.0
// EVAL_EXPRESSION: (x as IntArray)[0]
// EVAL_RESULT: 3
