package test

import java.util.function.Supplier

object Threading {
    @JvmStatic
    fun <T> compute(action: Supplier<T>): T = action.get()
}
