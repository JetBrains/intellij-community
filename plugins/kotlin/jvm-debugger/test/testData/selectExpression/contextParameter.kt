context(c<caret>tx: String)
fun foo(arg: String): String = ctx + arg

// EXPECTED: ctx
