class Outer {
    private val bar = Bar(1)

    fun register(callback: Runnable) {
        bar.registerCallback(callback)
    }

    internal class Opaque {
        internal var opaque: Boolean = false
        private var onlyInside = 0

        fun set(v: Boolean) {
            opaque = v
            onlyInside++
        }
    }

    internal inner class Bar internal constructor(x: Int) {
        internal fun registerCallback(callback: Runnable) {
            callback.run()
            helper()
        }

        private fun helper() {}
    }

    companion object {
        private fun update(o: Any?) {
            if (o is Opaque) {
                val op = o
                println(op.opaque)
            }
        }
    }
}
