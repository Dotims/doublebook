// Deliberately broken sale code. It ships in no image and exists to prove that the auditor works.
dependencies {
  implementation(project(":core"))
  implementation("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")

  testImplementation(project(":auditor"))
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-flyway")
  testImplementation("org.testcontainers:testcontainers-postgresql")
  testRuntimeOnly("org.flywaydb:flyway-database-postgresql")
  testImplementation("org.postgresql:postgresql")
}
