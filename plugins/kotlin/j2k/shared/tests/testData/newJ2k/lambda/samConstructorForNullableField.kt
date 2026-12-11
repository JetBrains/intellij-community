class Test {
    private var myResetRunnable: Runnable? = null

    fun schedule() {
        if (myResetRunnable == null) {
            myResetRunnable = Runnable { reset() }
        }
        myResetRunnable!!.run()
    }

    private fun reset() {
    }
}
