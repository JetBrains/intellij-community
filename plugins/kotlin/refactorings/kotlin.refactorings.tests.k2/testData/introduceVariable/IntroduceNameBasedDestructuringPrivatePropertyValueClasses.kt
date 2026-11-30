// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax -XXLanguage:+FullValueClasses
value class Secret(private val code: Int, val tag: String)

fun test(s: Secret) {
    <selection>s</selection>
}
