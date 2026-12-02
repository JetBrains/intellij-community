// SHOW_KOTLIN_VARIABLES

class Node(val default: IntArray)

fun main() {
    val obj = Node(intArrayOf(10, 20, 30))
    //Breakpoint!
    println(obj)
}

// An array property named with a Java keyword, and its element.

// VARIABLE_PATH: obj.default
// EVAL_EXPRESSION: obj.default

// VARIABLE_PATH: obj.default.0
// EVAL_EXPRESSION: obj.default[0]
