plugins {
    java
    id("io.micronaut.build.internal.jms-base")
    // its tests drive the development reloader, so their coverage counts in the aggregated report Sonar reads
    id("io.micronaut.build.internal.quality-checks")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

dependencies {
    testAnnotationProcessor(platform(mn.micronaut.core.bom))
    testAnnotationProcessor(mn.micronaut.inject.java)
    testImplementation(platform(mn.micronaut.core.bom))
    testImplementation(projects.micronautJmsActivemqArtemis)
    testImplementation(projects.micronautJmsActivemqClassic)
    // an embedded ActiveMQ "Classic" broker, whose connections tell whether the pool closed them
    testImplementation(libs.activemq.broker)
    testImplementation(mn.micronaut.dev.tck)
    // the reload harness compiles the application under test with the processors on the test classpath
    testImplementation(mn.micronaut.inject.java)
    testImplementation(platform(mnTest.boms.testcontainers))
    testImplementation(libs.testcontainers.activemq)
    testImplementation(mnTest.junit.jupiter.api)
    testRuntimeOnly(mnTest.junit.jupiter.engine)
    testRuntimeOnly(mnTest.junit.platform.launcher)
    testRuntimeOnly(mnLogging.logback.classic)
}
