open class Mid : Base() {
    override fun foo() {}
}

fun use(mid: Mid, leaf: Leaf) {
    mid.foo()
    leaf.foo()
}
