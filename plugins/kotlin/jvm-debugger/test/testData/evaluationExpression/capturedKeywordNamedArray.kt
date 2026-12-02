// SHOW_KOTLIN_VARIABLES

fun foo(f: () -> Unit) = f()

fun main() {
    val default = IntArray(3) { it * 10 }
    val `my value` = 7
    foo {
        //Breakpoint!
        println(default[0] + `my value`)
    }
}

// A captured array named with a Java keyword, and its element.

// VARIABLE_PATH: default
// EVAL_EXPRESSION: default

// VARIABLE_PATH: default.0
// EVAL_EXPRESSION: (default as IntArray)[0]

// A captured name that is not an identifier.
// VARIABLE_PATH: my value
// EVAL_EXPRESSION: `my value`
