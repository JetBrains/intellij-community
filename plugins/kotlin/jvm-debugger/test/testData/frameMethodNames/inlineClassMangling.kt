package inlineClassMangling

@JvmInline
value class S(val s: String) {
    fun member() = stop()

    fun memberWithParameter(other: S) = stop()
}

class Host {
    fun method(s: S) = stop()

    internal fun internalMethod(s: S) = stop()

    fun onlyReturnType(): S {
        stop()
        return S("")
    }

    fun nullableReturnType(): S? {
        stop()
        return null
    }

    val propertyType: S
        get() {
            stop()
            return S("")
        }

    fun `dashed-return`(): S {
        stop()
        return S("")
    }
}

var S.property: Int
    get() {
        stop()
        return 1
    }
    set(value) {
        stop()
    }

fun parameter(s: S) = stop()

fun nullableParameter(s: S?) = stop()

fun unsigned(u: UInt) = stop()

fun S.receiver() = stop()

context(s: S)
fun contextParameter() = stop()

fun <T : S> typeParameter(t: T) = stop()

fun default(s: S, x: Int = stop()) = x

fun S.lambda() {
    run2 { stop() }
}

fun run2(block: () -> Unit) = block()

fun outer(s: S) {
    fun local(s: S) = stop()
    local(s)
}

inline fun inlineFun(s: S) {
    stop()
}

inline fun inlineWithLambda(s: S, block: () -> Unit) {
    block()
}

fun callInlineWithLambda(s: S) {
    inlineWithLambda(s) { stop() }
}

fun callInlineWithMultilineLambda(s: S) {
    inlineWithLambda(s) {
        stop()
    }
}

// A source name can contain `-`
fun `dashed-name`(s: S) = stop()

fun `dashed-abcdefg`(s: S) = stop()

fun `dashed-lambda`(s: S) = run2 { stop() }

// These functions keep their names
fun `plain-dashed`() = stop()

fun `plain-abcdefg`() = stop()

fun `plain-impl`(x: Int) = stop()

// A frame shows the source name of a function with a `@JvmName`
@JvmName("custom")
fun jvmName(s: S) = stop()

@JvmName("custom-dashed")
fun dashedJvmName(s: S) = stop()

@JvmName("sameName-abcdefg")
fun sameName(s: S) = stop()

@get:JvmName("custom-getter")
val S.jvmNameProperty: Int
    get() {
        stop()
        return 1
    }

@JvmName("custom-without-inline-class")
fun jvmNameWithoutInlineClass() = stop()

@JvmName("custom-dashed-source")
fun `dashed-source`() = stop()

@JvmName("custom-lambda")
fun jvmNameLambda() = run2 { stop() }

@JvmName("custom-default")
fun jvmNameDefault(x: Int = stop()) = x

@JvmName("customInline")
inline fun jvmNameInline(block: () -> Unit) {
    block()
}

fun callJvmNameInline() {
    jvmNameInline { stop() }
}

fun stop(): Int {
    //Breakpoint!
    return 1
}

fun main() {
    val s = S("a")
    s.member()
    s.memberWithParameter(s)
    Host().method(s)
    Host().internalMethod(s)
    Host().onlyReturnType()
    Host().nullableReturnType()
    Host().propertyType
    Host().`dashed-return`()
    s.property
    s.property = 1
    parameter(s)
    nullableParameter(s)
    unsigned(1u)
    s.receiver()
    with(s) { contextParameter() }
    typeParameter(s)
    default(s)
    s.lambda()
    outer(s)
    inlineFun(s)
    callInlineWithLambda(s)
    callInlineWithMultilineLambda(s)
    `dashed-name`(s)
    `dashed-abcdefg`(s)
    `dashed-lambda`(s)
    `plain-dashed`()
    `plain-abcdefg`()
    `plain-impl`(1)
    jvmName(s)
    dashedJvmName(s)
    sameName(s)
    s.jvmNameProperty
    jvmNameWithoutInlineClass()
    `dashed-source`()
    jvmNameLambda()
    jvmNameDefault()
    callJvmNameInline()
}

