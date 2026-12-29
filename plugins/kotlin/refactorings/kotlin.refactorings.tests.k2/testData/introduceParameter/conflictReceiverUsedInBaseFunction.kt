// WITH_DEFAULT_VALUE: false
open class Base {
    open fun String.calculate(): Int = this.hashCode()
}

class Derived : Base() {
    override fun String.calculate(): Int = <selection>this.hashCode()</selection>
}
