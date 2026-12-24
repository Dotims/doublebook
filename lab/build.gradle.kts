// Deliberately broken sale code. It ships in no image and exists to prove that the auditor works.
dependencies {
  implementation(project(":core"))
  implementation("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")

  testImplementation(project(":attacker"))
  testImplementation(project(":auditor"))
  testImplementation(project(":contract"))
  testImplementation(project(":payment-sim"))
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-flyway")
  testImplementation("org.testcontainers:testcontainers-postgresql")
  testImplementation("org.testcontainers:testcontainers-kafka")
  testImplementation("org.apache.kafka:kafka-clients")
  testRuntimeOnly("org.flywaydb:flyway-database-postgresql")
  testImplementation("org.postgresql:postgresql")
}

// Breaking things takes minutes, so it is a task of its own.
tasks.test { useJUnitPlatform { excludeTags("faults") } }

tasks.register<Test>("faults") {
  description = "Breaks the core, its database and the network while buyers use the sale."
  group = "verification"
  testClassesDirs = sourceSets.test.get().output.classesDirs
  classpath = sourceSets.test.get().runtimeClasspath
  useJUnitPlatform { includeTags("faults") }
}
