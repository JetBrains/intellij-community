class Foo(val n: Int)
class Box<T>(val value: T)

fun main() {
    val ia = intArrayOf(1, 2)
    val ai = arrayOf(3, 4)
    val aia = arrayOf(intArrayOf(5, 6))
    val aaia = arrayOf(arrayOf(intArrayOf(7, 8, 9), intArrayOf(10, 11, 12)))
    val aas = arrayOf(arrayOf("p", "q"))
    val foos = arrayOf(Foo(13))
    val boxes = arrayOf(Box("w"))
    val anyIa: Any = intArrayOf(1, 2)
    val anyAi: Any = arrayOf(3, 4)
    val anyAia: Any = arrayOf(intArrayOf(5, 6))
    val anyAaia: Any = arrayOf(arrayOf(intArrayOf(7, 8, 9), intArrayOf(10, 11, 12)))
    val anyAas: Any = arrayOf(arrayOf("p", "q"))
    val anyFoos: Any = arrayOf(Foo(13))
    val anyBoxes: Any = arrayOf(Box("w"))
    val anyLists: Any = arrayOf(listOf("x"))
    val anyObjects: Any = arrayOf<Any>("y")
    val anyEntries: Any = mapOf("k" to "v").entries.toTypedArray()
    //Breakpoint!
    println()
}

// VARIABLE_PATH: ia.1
// EVAL_EXPRESSION: ia[1]
// EVAL_RESULT: 2

// VARIABLE_PATH: ai.1
// EVAL_EXPRESSION: ai[1]
// EVAL_RESULT: 4

// VARIABLE_PATH: aia.0.1
// EVAL_EXPRESSION: (aia[0] as IntArray)[1]
// EVAL_RESULT: 6

// VARIABLE_PATH: aaia.0.1.2
// EVAL_EXPRESSION: (aaia[0] as Array<IntArray>)[1][2]
// EVAL_RESULT: 12

// VARIABLE_PATH: aas.0.1
// EVAL_EXPRESSION: (aas[0] as Array<kotlin.String>)[1]
// EVAL_RESULT: q

// VARIABLE_PATH: foos.0.n
// EVAL_EXPRESSION: (foos[0] as Foo).n
// EVAL_RESULT: 13

// VARIABLE_PATH: boxes.0.value
// EVAL_EXPRESSION: (boxes[0] as Box<*>).value
// EVAL_RESULT: w

// VARIABLE_PATH: anyIa.1
// EVAL_EXPRESSION: (anyIa as IntArray)[1]
// EVAL_RESULT: 2

// VARIABLE_PATH: anyAi.1
// EVAL_EXPRESSION: (anyAi as Array<kotlin.Int>)[1]
// EVAL_RESULT: 4

// VARIABLE_PATH: anyAia.0.1
// EVAL_EXPRESSION: (anyAia as Array<IntArray>)[0][1]
// EVAL_RESULT: 6

// VARIABLE_PATH: anyAaia.0.1.2
// EVAL_EXPRESSION: (anyAaia as Array<Array<IntArray>>)[0][1][2]
// EVAL_RESULT: 12

// VARIABLE_PATH: anyAas.0.1
// EVAL_EXPRESSION: (anyAas as Array<Array<kotlin.String>>)[0][1]
// EVAL_RESULT: q

// VARIABLE_PATH: anyFoos.0.n
// EVAL_EXPRESSION: (anyFoos as Array<Foo>)[0].n
// EVAL_RESULT: 13

// VARIABLE_PATH: anyBoxes.0.value
// EVAL_EXPRESSION: (anyBoxes as Array<Box<*>>)[0].value
// EVAL_RESULT: w

// VARIABLE_PATH: anyLists.0.0
// EVAL_EXPRESSION: (anyLists as Array<kotlin.collections.List<*>>)[0].get(0)
// EVAL_RESULT: x

// VARIABLE_PATH: anyObjects.0
// EVAL_EXPRESSION: (anyObjects as Array<kotlin.Any>)[0]
// EVAL_RESULT: y

// VARIABLE_PATH: anyEntries.0.key
// EVAL_EXPRESSION: (anyEntries as Array<kotlin.collections.Map.Entry<*, *>>)[0].key
// EVAL_RESULT: k
