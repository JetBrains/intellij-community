data class My(val tag: String, private val code: Int)

fun foo(list: List<My>) {
    list<caret>
}
