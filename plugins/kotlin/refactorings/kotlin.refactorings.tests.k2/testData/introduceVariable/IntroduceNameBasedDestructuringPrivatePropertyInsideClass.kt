// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
data class DSecret(private val code: Int, val tag: String) {
    fun test(s: DSecret) {
        <selection>s</selection>
    }
}
