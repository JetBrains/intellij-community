import test.Threading.compute
import java.util.function.Supplier

class Test {
    private fun process(): Boolean {
        return true
    }

    fun run() {
        if (compute<Boolean>(Supplier { process() })) {
            println()
        }
    }
}
