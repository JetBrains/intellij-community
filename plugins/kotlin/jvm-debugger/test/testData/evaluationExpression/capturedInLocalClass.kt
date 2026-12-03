fun main() {
    val plain = 1
    class Local {
        fun show() {
            //Breakpoint!
            println(plain)
        }
    }
    Local().show()
}

// KTIJ-19880: a local class captures `plain` as the field `$plain`.
// VARIABLE_PATH: this.$plain
// EVAL_EXPRESSION: plain
// EVAL_RESULT: 1
