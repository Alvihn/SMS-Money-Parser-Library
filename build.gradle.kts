import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `maven-publish`
}

// JitPack builds a tag as com.github.<owner>:<repo>:<tag>, so these match what users will type.
group = "com.github.Alvihn"
version = (findProperty("releaseVersion") as String?) ?: "0.1.0"

// Target Java 17 bytecode with whatever JDK runs Gradle (Android Studio ships one), rather than
// requiring a separate JDK 17 install.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed") }
    // Tests read COVERAGE.md and the JSON Schema from the repository root.
    workingDir = rootDir
}

publishing {
    publications {
        create<MavenPublication>("library") {
            from(components["java"])
            artifactId = "sms-money-parser-library"
            pom {
                name.set("sms-money-parser-library")
                description.set("Offline parser for mobile money and bank SMS: M-PESA, MTN MoMo, Airtel Money, Telecel Cash and more.")
                url.set("https://github.com/Alvihn/sms-money-parser-library")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
            }
        }
    }
}

// Command-line helper for contributors: ./gradlew cli --args="parse MPESA '...'"
tasks.register<JavaExec>("cli") {
    group = "sms-money-parser-library"
    description = "Parse, draft, anonymise or check messages from the command line."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.alvihn.smsparser.cli.CliKt")
    workingDir = rootDir
    standardInput = System.`in`
}

tasks.register<JavaExec>("coverage") {
    group = "sms-money-parser-library"
    description = "Rewrite COVERAGE.md from the bundled templates and samples."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.alvihn.smsparser.cli.CliKt")
    workingDir = rootDir
    args("coverage", "COVERAGE.md")
}
