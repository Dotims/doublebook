plugins { id("org.springframework.boot") }

// The judge must not share code with the defendant.
configurations.configureEach {
  withDependencies {
    check(none { it is ProjectDependency && it.name == "core" }) {
      "auditor must not depend on core"
    }
  }
}

dependencies {
  implementation("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  implementation("org.springframework.boot:spring-boot-starter-flyway")
  implementation("org.springframework.boot:spring-boot-starter-actuator")
  implementation("org.apache.kafka:kafka-clients")
  runtimeOnly("org.flywaydb:flyway-database-postgresql")
  runtimeOnly("org.postgresql:postgresql")

  testImplementation("org.postgresql:postgresql")
  testImplementation("org.testcontainers:testcontainers-postgresql")
}
