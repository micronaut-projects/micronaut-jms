plugins {
    java
    id("io.micronaut.build.internal.jms-base")
    // its tests drive the development reloader, so their coverage counts in the aggregated report Sonar reads
    id("io.micronaut.build.internal.quality-checks")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

// -PdevReloadAwsVersion=<version> runs the suite against a micronaut-aws with development support, such as a
// snapshot, with which the client micronaut-aws builds is retained across a restart. A snapshot comes from the
// Central snapshots repository, from which only micronaut-aws snapshots are resolved.
// Remove once the build moves to a micronaut-aws release that carries it.
val devReloadAwsVersion = providers.gradleProperty("devReloadAwsVersion")
if (devReloadAwsVersion.isPresent) {
    repositories {
        maven {
            url = uri("https://central.sonatype.com/repository/maven-snapshots/")
            mavenContent {
                snapshotsOnly()
            }
            content {
                includeGroup("io.micronaut.aws")
            }
        }
    }
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "io.micronaut.aws") {
                useVersion(devReloadAwsVersion.get())
                because("the dev reload suite runs against the development support of micronaut-aws")
            }
        }
    }
}

dependencies {
    testAnnotationProcessor(platform(mn.micronaut.core.bom))
    testAnnotationProcessor(mn.micronaut.inject.java)
    testImplementation(platform(mn.micronaut.core.bom))
    testImplementation(projects.micronautJmsActivemqArtemis)
    testImplementation(projects.micronautJmsSqs)
    testImplementation(projects.micronautJmsActivemqClassic)
    // an embedded ActiveMQ "Classic" broker, whose connections tell whether the pool closed them
    testImplementation(libs.activemq.broker)
    testImplementation(mn.micronaut.dev.tck)
    // the reload harness compiles the application under test with the processors on the test classpath
    testImplementation(mn.micronaut.inject.java)
    testImplementation(platform(mnTest.boms.testcontainers))
    testImplementation(libs.testcontainers.activemq)
    testImplementation(libs.testcontainers.localstack)
    testImplementation(mnTest.junit.jupiter.api)
    testRuntimeOnly(mnTest.junit.jupiter.engine)
    testRuntimeOnly(mnTest.junit.platform.launcher)
    testRuntimeOnly(mnLogging.logback.classic)
}
