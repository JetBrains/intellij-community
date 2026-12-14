package test

object Api {
    @JvmStatic fun <T> describe(t: T): String = t.toString()
}
