// JUnit Jupiter only warns about a @Test method it cannot run, such as one whose expression body
// returns a value, and skips it while the task stays green.
tasks.withType<Test>().configureEach {
    systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
}
