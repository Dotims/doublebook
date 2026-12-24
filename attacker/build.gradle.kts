plugins { application }

application { mainClass = "dev.doublebook.attacker.Main" }

dependencies {
  implementation("tools.jackson.core:jackson-databind")
  testImplementation(project(":contract"))
}

tasks.named<JavaExec>("run") { standardInput = System.`in` }
