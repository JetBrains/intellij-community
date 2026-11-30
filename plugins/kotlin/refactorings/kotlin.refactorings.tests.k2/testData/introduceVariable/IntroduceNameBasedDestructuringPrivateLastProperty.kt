// COMPILER_ARGUMENTS: -Xname-based-destructuring=only-syntax
data class Row(val name: String, val tag: String, private val code: Int)

fun test(r: Row) {
    <selection>r</selection>
}
