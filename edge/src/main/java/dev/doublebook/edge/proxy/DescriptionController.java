package dev.doublebook.edge.proxy;

import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The description of everything that this and the services behind it answer. */
@RestController
class DescriptionController {

  private final byte[] description;

  DescriptionController(@Value("classpath:openapi.yaml") Resource file) throws IOException {
    this.description = file.getContentAsByteArray();
  }

  @GetMapping("/api/v1/openapi.yaml")
  ResponseEntity<byte[]> description() {
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_YAML).body(description);
  }
}
