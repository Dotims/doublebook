package dev.doublebook.lab;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.contract.Contract;
import tools.jackson.databind.json.JsonMapper;

/** What the auditor tells everybody has to look the way docs/openapi.yaml says. */
final class Told {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private Told() {}

  static void asDescribed(Auditor auditor) {
    Contract.checkMessage("AuditStatus", JSON.writeValueAsString(auditor.status()));
    auditor
        .violations()
        .forEach(
            violation -> Contract.checkMessage("Violation", JSON.writeValueAsString(violation)));
  }
}
