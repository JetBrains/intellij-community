internal class User {
    var age: Int = 0
}

internal object UserService {
    fun isAdult(user: User): Boolean {
        return user.age >= 18
    }

    fun countAdults(users: List<User?>): Long {
        return users.stream().filter { user: User? -> UserService.isAdult(user!!) }.count()
    }
}
