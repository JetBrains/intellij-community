// SHOW_KOTLIN_VARIABLES

class Foo(val n: Int)

fun foo(f: () -> Unit) = f()

fun main() {
    val aia = arrayOf(intArrayOf(1, 2))
    val lia = listOf(intArrayOf(3, 4))
    val foos = arrayOf(Foo(5))
    foo {
        listOf(1).forEach {
            //Breakpoint!
            println(aia.size + lia.size + foos.size + it)
        }
    }
}

// VARIABLE_PATH: aia.0.1
// EVAL_EXPRESSION: (aia as Array<IntArray>)[0][1]
// EVAL_RESULT: 2

// VARIABLE_PATH: lia.0.1
// EVAL_EXPRESSION: ((lia as kotlin.collections.List<*>).get(0) as IntArray)[1]
// EVAL_RESULT: 4

// VARIABLE_PATH: foos.0.n
// EVAL_EXPRESSION: (foos as Array<Foo>)[0].n
// EVAL_RESULT: 5
