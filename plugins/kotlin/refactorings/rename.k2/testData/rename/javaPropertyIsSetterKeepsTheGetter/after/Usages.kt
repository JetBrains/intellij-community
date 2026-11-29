import testing.Flag

fun use(flag: Flag) {
    val active = flag.isActive
    flag.setEnabled(!active)
}