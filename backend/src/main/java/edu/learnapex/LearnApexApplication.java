package edu.learnapex;

import java.time.Duration;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class LearnApexApplication {
    public static void main(String[] args) {
        SpringApplication.run(LearnApexApplication.class, args);
    }
}

@RestController
class StatusController {
    private final RestClient algorithm;

    StatusController(@Value("${learnapex.algorithm-url}") String algorithmUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(1));
        factory.setReadTimeout(Duration.ofSeconds(2));
        algorithm = RestClient.builder().baseUrl(algorithmUrl).requestFactory(factory).build();
    }

    @GetMapping("/api/v1/status")
    ResponseEntity<Map<String, String>> status() {
        boolean available;
        try {
            JsonNode result = algorithm.get().uri("/health").retrieve().body(JsonNode.class);
            available = result != null && "UP".equals(result.path("status").asText());
        } catch (RestClientException exception) {
            available = false;
        }
        return ResponseEntity.status(available ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
            .body(Map.of("backend", "UP", "algorithm", available ? "UP" : "DOWN"));
    }
}
