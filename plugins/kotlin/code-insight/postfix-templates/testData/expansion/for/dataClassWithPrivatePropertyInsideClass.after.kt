data class My(private val code: Int, val tag: String) {
    fun foo(list: List<My>) {
        for ((<selection>code<caret></selection>, tag) in list) {

        }
    }
}
