internal class Outer {
    fun f(i: I) {
        i.m()
    }

    internal interface I {
        fun m() {
        }

        fun d() {
            m()
        }
    }
}
