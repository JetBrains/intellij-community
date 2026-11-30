data class My(val tag: String, private val code: Int)

fun foo(list: List<My>) {
    for ((<selection>tag<caret></selection>) in list) {

    }
}
