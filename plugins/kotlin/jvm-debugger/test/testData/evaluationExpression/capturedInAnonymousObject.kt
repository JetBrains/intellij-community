fun main() {
    val default = IntArray(3)
    val `when` = "w"
    val `my value` = 7
    val plain = 1
    val r = object : Runnable {
        override fun run() {
            //Breakpoint!
            println("${default[0]} ${`when`} ${`my value`} $plain")
        }
    }
    r.run()
}

// KTIJ-19880: inside the class a captured value is evaluated by its source name, not by the field `$name`.
// VARIABLE_PATH: this.$default
// EVAL_EXPRESSION: default
// EVAL_RESULT: [0, 0, 0]
// VARIABLE_PATH: this.$default.1
// EVAL_EXPRESSION: default[1]
// EVAL_RESULT: 0
// VARIABLE_PATH: this.$when
// EVAL_EXPRESSION: `when`
// EVAL_RESULT: w
// VARIABLE_PATH: this.$my value
// EVAL_EXPRESSION: `my value`
// EVAL_RESULT: 7
// VARIABLE_PATH: this.$plain
// EVAL_EXPRESSION: plain
// EVAL_RESULT: 1
