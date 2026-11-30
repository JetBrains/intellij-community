data class My(private val code: Int, val tag: String)

fun foo(list: List<My>) {
    for (<selection>my<caret></selection> in list) {

    }
}
