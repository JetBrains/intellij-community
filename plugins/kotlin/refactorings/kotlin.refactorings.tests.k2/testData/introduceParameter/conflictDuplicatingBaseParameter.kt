open class B {
    open fun foo(i: Int) {}
}

class C : B() {
    override fun foo(a: Int) {
        val x = <selection>1</selection>
    }
}
