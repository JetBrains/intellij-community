fun main() {
    val lia = listOf(intArrayOf(1, 2))
    val lli = listOf(listOf("u", "v"))
    val alai = arrayListOf(arrayOf(7, 8))
    val mla = mutableListOf<Any>(intArrayOf(9))
    val ali = arrayOf(listOf("m", "n"))
    //Breakpoint!
    println()
}

// VARIABLE_PATH: lia.0.1
// EVAL_EXPRESSION: (lia.get(0) as IntArray)[1]
// EVAL_RESULT: 2

// VARIABLE_PATH: lli.0.1
// EVAL_EXPRESSION: (lli.get(0) as kotlin.collections.List<*>).get(1)
// EVAL_RESULT: v

// VARIABLE_PATH: alai.0.1
// EVAL_EXPRESSION: (alai.get(0) as Array<kotlin.Int>)[1]
// EVAL_RESULT: 8

// VARIABLE_PATH: mla.0.0
// EVAL_EXPRESSION: (mla.get(0) as IntArray)[0]
// EVAL_RESULT: 9

// VARIABLE_PATH: ali.0.1
// EVAL_EXPRESSION: (ali[0] as kotlin.collections.List<*>).get(1)
// EVAL_RESULT: n
