plugins {
    java
    jacoco
    id("org.springframework.boot") version "4.1.1"
    id("io.spring.dependency-management") version "1.1.7"
    id("com.diffplug.spotless") version "8.10.2"
    id("info.solidsoft.pitest") version "1.19.0"
}

group = "dev.guillen"
version = "0.1.0"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

val testcontainersVersion = "2.0.5"

// Security patches newer than Spring Boot 4.1.1 manages, found by the image scan (Trivy).
// Remove each line once a Boot release ships that version or later.
// CVE-2026-65182, CVE-2026-65905 and CVE-2026-68525 are fixed in 11.0.26; 11.0.27 is the latest patch.
extra["tomcat.version"] = "11.0.27"
extra["jackson-bom.version"] = "3.1.7" // CVE-2026-68497, CVE-2026-91776, CVE-2026-91777
// The same CVEs in Jackson 2, which only springdoc uses; it asks for 2.22, Boot pinned 2.21.
extra["jackson-2-bom.version"] = "2.22.3"

dependencyManagement {
    dependencies {
        // CVE-2026-106451 (code execution through an insecure temporary file), in the version that
        // kafka-clients 4.2.1 brings. Remove once kafka-clients depends on 1.11.4 or later.
        dependency("at.yawk.lz4:lz4-java:1.16.0")
        // CVE-2026-108106 and CVE-2026-93451, in the snappy-java 1.1.10.7 that kafka-clients brings.
        // Remove once kafka-clients depends on 1.1.10.9 or later.
        dependency("org.xerial.snappy:snappy-java:1.1.10.12")
    }
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.1.1")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("io.micrometer:micrometer-registry-prometheus")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:testcontainers-postgresql:$testcontainersVersion")
    testImplementation("org.testcontainers:testcontainers-kafka:$testcontainersVersion")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
    testImplementation("net.jqwik:jqwik:1.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial", "-Werror"))
}

tasks.test {
    useJUnitPlatform {
        includeEngines("junit-jupiter", "jqwik", "archunit")
    }
    maxHeapSize = "1g"
    // OpenApiContractIT rewrites docs/openapi.json when this is "true"; a change must rerun tests.
    inputs.property("updateOpenApi", providers.environmentVariable("UPDATE_OPENAPI").orElse(""))
    // The contract itself is compared by that test, so an edit to it must rerun tests too.
    inputs.file("docs/openapi.json").withPathSensitivity(PathSensitivity.RELATIVE)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    finalizedBy(tasks.jacocoTestReport)
}

val coverageExclusions = listOf("**/config/**", "**/LedgerApplication*")

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required = true
        html.required = true
    }
    classDirectories.setFrom(files(classDirectories.files.map { fileTree(it) { exclude(coverageExclusions) } }))
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    classDirectories.setFrom(files(classDirectories.files.map { fileTree(it) { exclude(coverageExclusions) } }))
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.85".toBigDecimal()
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification)
}

// Mutation testing of the domain: every rule about money has a test that notices if it changes.
// Run with ./gradlew pitest (CI does); the report is in build/reports/pitest.
pitest {
    pitestVersion = "1.30.1"
    junit5PluginVersion = "1.2.3"
    // The build already declares the JUnit Platform launcher (JUnit 6); the plugin would add a
    // JUnit 5 one, which cannot run JUnit 6 tests.
    addJUnitPlatformLauncher = false
    targetClasses = setOf("dev.guillen.ledger.domain.*")
    targetTests = setOf("dev.guillen.ledger.domain.*")
    // Property tests draw random inputs; PIT needs repeatable runs.
    excludedTestClasses = setOf("dev.guillen.ledger.domain.LedgerInvariantsProperties")
    threads = 4
    outputFormats = setOf("HTML", "XML")
    timestampedReports = false
    // 191 of 192 mutants are killed. The survivor turns "signedAmount < 0" into "<= 0" in
    // Account.checkCanApply, which only differs for a posting of 0, and postings are never 0.
    mutationThreshold = 99
}

spotless {
    java {
        target("src/**/*.java")
        googleJavaFormat()
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint()
    }
}
