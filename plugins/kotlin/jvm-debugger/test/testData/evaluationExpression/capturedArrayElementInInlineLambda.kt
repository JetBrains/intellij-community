// SHOW_KOTLIN_VARIABLES

fun foo(f: () -> Unit) = f()

fun main() {
    val a = intArrayOf(5, 6)
    val b = arrayOf(1, 2, 3)
    foo {
        listOf(1).forEach {
            //Breakpoint!
            println(a[it] + b[it])
        }
    }
}

// VARIABLE_PATH: a
// EVAL_EXPRESSION: a
// EVAL_RESULT: [5, 6]

// VARIABLE_PATH: a.0
// EVAL_EXPRESSION: (a as IntArray)[0]
// EVAL_RESULT: 5

// VARIABLE_PATH: b.0
// EVAL_EXPRESSION: (b as Array<kotlin.Int>)[0]
// EVAL_RESULT: 1
