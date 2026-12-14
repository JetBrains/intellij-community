internal class Outer {
    /** Reads [A.secret].  */
    fun f() {
    }

    internal class A {
        private var secret = 0

        fun g() {
            secret++
        }
    }
}
