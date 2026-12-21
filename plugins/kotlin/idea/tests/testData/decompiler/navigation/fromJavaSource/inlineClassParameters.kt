package testData.libraries

@JvmInline
value class Wrapper(val value: String)

@JvmName("withWrapper")
fun withWrapper(wrapper: Wrapper, count: Int) {}

@JvmName("withWrapper")
fun withWrapper(wrapper: Wrapper, flag: Boolean) {}

@JvmName("wrapperExtension")
fun Wrapper.wrapperExtension(other: Wrapper) {}

class WrapperHolder {
    @JvmName("hold")
    fun hold(wrapper: Wrapper) {}
}
