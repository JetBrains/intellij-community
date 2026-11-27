class Holder(val arr: IntArray, val list: List<IntArray>)

fun main() {
    val obj = Holder(intArrayOf(1, 2), listOf(intArrayOf(3, 4)))
    val anyObj: Any = Holder(intArrayOf(1, 2), listOf(intArrayOf(3, 4)))
    val p = Pair(intArrayOf(5), arrayOf("x"))
    //Breakpoint!
    println()
}

// VARIABLE_PATH: obj.arr.1
// EVAL_EXPRESSION: obj.arr[1]
// EVAL_RESULT: 2

// VARIABLE_PATH: obj.list.0.1
// EVAL_EXPRESSION: (obj.list.get(0) as IntArray)[1]
// EVAL_RESULT: 4

// VARIABLE_PATH: anyObj.arr.1
// EVAL_EXPRESSION: (anyObj as Holder).arr[1]
// EVAL_RESULT: 2

// VARIABLE_PATH: anyObj.list.0.1
// EVAL_EXPRESSION: (anyObj as Holder).list.get(0)[1]
// EVAL_RESULT: 4

// VARIABLE_PATH: p.first.0
// EVAL_EXPRESSION: (p.first as IntArray)[0]
// EVAL_RESULT: 5

// VARIABLE_PATH: p.second.0
// EVAL_EXPRESSION: (p.second as Array<kotlin.String>)[0]
// EVAL_RESULT: x
