internal class Outer {
    var a: A = A(1)

    internal class A private constructor() {
        internal constructor(x: Int) : this()
    }

    internal open class B internal constructor()

    internal class C : B()
}
