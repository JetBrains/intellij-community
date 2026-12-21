@file:OptIn(ExperimentalUnsignedTypes::class)

package suspendFunWithInlineClassParameters

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

@JvmInline
value class A(val s: String)

@JvmInline
value class B(val s: String?)

fun main() {
    val cnt = Continuation<UInt>(EmptyCoroutineContext) { }
    val result = suspend { test1(1u, A("x"), B(null), ubyteArrayOf(255u)) }.startCoroutine(cnt)
    println(result)
}

suspend fun test1(i: UInt, inlineParam: A, nullableParam: B, bytes: UByteArray): UInt {
    val test1 = "a"
    a(test1)
    return i + inlineParam.s.length.toUInt() + (nullableParam.s?.length ?: 0).toUInt() + bytes[0]
}

suspend fun a(aParam: String) {
    val a = "a"
    b(a)
    a + aParam
}

suspend fun b(bParam: String) {
    val b = "b"
    //Breakpoint!
    b + 1
}

// PRINT_FRAME
// REGISTRY: debugger.async.stacks.coroutines=false

// EXPRESSION: inlineParam.s
// EXPRESSION: nullableParam.s
// EXPRESSION: i.toInt()
// EXPRESSION: bytes[0].toInt()
