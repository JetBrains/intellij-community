// WITH_DEFAULT_VALUE: false

class A: I {
    override fun m(a: Int) {
        val p = a + <selection>1</selection>
    }
}
