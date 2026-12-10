import java.util.List;

class User {
    int age = 0;
}

class UserService {
    static boolean isAdult(User user) {
        return user.age >= 18;
    }

    static long countAdults(List<User> users) {
        return users.stream().filter(UserService::isAdult).count();
    }
}
