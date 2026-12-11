class Outer {
    private val myListener = Listener()

    fun start() {
        val listener = Listener()
        listener.onEvent()
    }

    fun handle() {
    }

    internal inner class Listener {
        fun onEvent() {
            handle()
        }
    }
}
