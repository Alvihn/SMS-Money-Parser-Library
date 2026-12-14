// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

// app/build.gradle.kts
dependencies {
    // Replace 0.1.0 with the latest release tag.
    implementation("com.github.Alvihn:sms-money-parser-library:0.1.0")
}
