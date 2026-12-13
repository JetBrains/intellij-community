import test.ExtensionPoint
import test.Overrider
import java.util.function.Function

class Test {
    private val point = ExtensionPoint<Overrider>()

    fun actionId(): String {
        val id = point.computeSafeIfAny<String>(Function { overrider: Overrider? -> overrider!!.actionId() })
        return if (id != null) id else "default"
    }
}