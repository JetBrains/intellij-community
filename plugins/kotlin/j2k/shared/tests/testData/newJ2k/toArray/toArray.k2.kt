// ERROR: INITIALIZER_TYPE_MISMATCH
class Foo {
    fun test() {
        val list = listOf("a", "b")
        val array1: Array<Any?> = list.toTypedArray()
        val array2: Array<Any?> = list.toTypedArray<String?>()
    }
}
