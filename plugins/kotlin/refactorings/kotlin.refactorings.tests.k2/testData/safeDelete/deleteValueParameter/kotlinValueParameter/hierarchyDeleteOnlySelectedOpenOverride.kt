// SAFE_DELETE_OPTIONS: deleteHierarchy=false
open class Base {
    open fun foo(<caret>unused: Int) {}
}

open class Mid : Base() {
    override fun foo(value: Int) {}
}

class Leaf : Mid() {
    override fun foo(value: Int) {}
}
