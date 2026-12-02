// SHOW_KOTLIN_VARIABLES

private fun foo(f: () -> Unit) = f()

fun main() {
    val default = IntArray(3)
    val obj = object {
        val default = arrayOf(
            object {
                val default = arrayOf(
                    object {
                        val default = arrayOf(
                            object {
                                val default = 42
                            }
                        )
                    }
                )
            }
        )
    }
    foo {
        obj.default[0].default[0].default[0].default + 1
        //Breakpoint!
        println(default[0])
    }
}

// VARIABLE_PATH: default
// EVAL_EXPRESSION: default

// VARIABLE_PATH: obj.default.0.default.0.default.0.default
// EVAL_EXPRESSION: obj.default[0].default[0].default[0].default
