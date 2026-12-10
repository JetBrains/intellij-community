// COMPILER_ARGUMENTS: -Xexpect-actual-classes
abstract class JvmRoot

abstract class JvmBase : JvmRoot()

actual typealias Base = JvmBase
