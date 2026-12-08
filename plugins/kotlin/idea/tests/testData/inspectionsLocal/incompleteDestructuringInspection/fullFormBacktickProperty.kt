// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses

value class Word(val `in`: String, val out: String)

fun test(w: Word) {
    (val <caret>o = out) = w
    println(o)
}
