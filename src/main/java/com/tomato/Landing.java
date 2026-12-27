package com.tomato;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class Landing {
  @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
  String home() {
    return "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">"
        + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
        + "<title>Tomato API</title><main><h1>Tomato API</h1>"
        + "<p><a href=\"/docs\">Swagger API documentation</a></p>"
        + "<p><a href=\"/actuator/health\">Service health</a></p></main></html>";
  }
}
