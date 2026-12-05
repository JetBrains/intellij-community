// SHOW_KOTLIN_VARIABLES

class KeywordFields(val default: String, val `when`: Int, val `my value`: Int = 7)

fun main() {
    val obj = KeywordFields("hello", 42)
    val any: Any = KeywordFields("hi", 1)
    //Breakpoint!
    println("$obj $any")
}

// A Java keyword needs no backticks in Kotlin, a Kotlin hard keyword does.
// VARIABLE_PATH: obj.default
// EVAL_EXPRESSION: obj.default
// EVAL_RESULT: hello

// VARIABLE_PATH: obj.when
// EVAL_EXPRESSION: obj.`when`
// EVAL_RESULT: 42

// A name that is not an identifier needs backticks too.
// VARIABLE_PATH: obj.my value
// EVAL_EXPRESSION: obj.`my value`
// EVAL_RESULT: 7

// The declared type is not the runtime type: the receiver needs a cast.
// VARIABLE_PATH: any.default
// EVAL_EXPRESSION: (any as KeywordFields).default
// EVAL_RESULT: hi
