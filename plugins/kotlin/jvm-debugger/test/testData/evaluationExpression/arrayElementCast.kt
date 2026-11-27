fun main() {
    val c = arrayOf(intArrayOf(1, 2), intArrayOf(3, 4))
    val o: Any = intArrayOf(5, 6)
    val s: Any = arrayOf("x", "y")
    val e: Any = arrayOf(intArrayOf(7, 8))
    val d: Any = arrayOf(arrayOf("z"))
    //Breakpoint!
    println()
}

// VARIABLE_PATH: c.0.1
// EVAL_EXPRESSION: (c[0] as IntArray)[1]
// EVAL_RESULT: 2

// VARIABLE_PATH: o.0
// EVAL_EXPRESSION: (o as IntArray)[0]
// EVAL_RESULT: 5

// VARIABLE_PATH: s.1
// EVAL_EXPRESSION: (s as Array<kotlin.String>)[1]
// EVAL_RESULT: y

// VARIABLE_PATH: e.0
// EVAL_EXPRESSION: (e as Array<IntArray>)[0]
// EVAL_RESULT: [7, 8]

// VARIABLE_PATH: d.0
// EVAL_EXPRESSION: (d as Array<Array<kotlin.String>>)[0]
// EVAL_RESULT: ["z"]
