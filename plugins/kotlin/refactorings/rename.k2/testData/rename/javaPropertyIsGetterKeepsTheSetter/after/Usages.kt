import testing.Flag

fun use(flag: Flag) {
    val active = flag.isEnabled
    flag.setActive(!active)
}