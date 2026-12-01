// scripts/test.sh isolated: every test class in its own JVM, so a test that only passes thanks to state another class
// left behind (a singleton hook, a leaked coroutine) fails every time instead of at random in CI.
allprojects { tasks.withType<Test>().configureEach { forkEvery = 1 } }
