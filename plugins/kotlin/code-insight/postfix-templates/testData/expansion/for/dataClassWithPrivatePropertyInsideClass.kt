data class My(private val code: Int, val tag: String) {
    fun foo(list: List<My>) {
        list<caret>
    }
}
