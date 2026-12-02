// SHOW_KOTLIN_VARIABLES

fun foo(f: () -> Unit) = f()

fun main() {
    val default = "hello"
    foo {
        //Breakpoint!
        println(default)
    }
}

// A captured value named with a Java keyword is prefilled by its source name.
// VARIABLE_PATH: default
// EVAL_EXPRESSION: default
