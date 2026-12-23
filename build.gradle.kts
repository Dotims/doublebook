plugins {
  id("org.springframework.boot") version "4.2.1" apply false
  id("com.diffplug.spotless") version "8.12.0" apply false
}

subprojects {
  apply(plugin = "java")
  apply(plugin = "com.diffplug.spotless")

  group = "dev.doublebook"
  version = "0.1.0"

  repositories { mavenCentral() }

  extensions.configure<JavaPluginExtension> {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
  }

  dependencies {
    "implementation"(platform("org.springframework.boot:spring-boot-dependencies:4.2.1"))
    "testImplementation"("org.junit.jupiter:junit-jupiter")
    "testImplementation"("org.assertj:assertj-core")
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
  }

  tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-serial", "-Werror", "-parameters"))
  }

  tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    maxHeapSize = "768m"
    systemProperty("doublebook.rootDir", rootDir.absolutePath)
    testLogging {
      events("passed", "failed", "skipped")
      showStandardStreams = false
      exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
  }

  extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
    java {
      googleJavaFormat()
      removeUnusedImports()
    }
  }
}
