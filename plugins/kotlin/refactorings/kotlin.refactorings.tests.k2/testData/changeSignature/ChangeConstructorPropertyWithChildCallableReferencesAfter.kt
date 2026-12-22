open class A(open val b: String)

class B : A("b") {
    override val b: String
        get() = super.b
}

class C(override val b: String) : A(b)

fun t() {
    val a = A("aa")
    a.b
    a::b
    A::b

    val b = B()
    b.b
    b::b
    B::b

    val c = C("c")
    c.b
    c::b
    C::b
}
