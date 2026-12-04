package br.com.goodware.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OsvDependencyScannerTest {
    private static final String LOCK = """
        {"lockfileVersion":3,"packages":{
          "":{"name":"fixture"},
          "node_modules/example":{"version":"1.0.0","resolved":"https://registry.npmjs.org/example/-/example-1.0.0.tgz"},
          "node_modules/private":{"version":"1.0.0","resolved":"https://example.invalid/private"}
        }}
        """;

    @Test
    @SuppressWarnings("unchecked")
    void reportsKnownAdvisoryAndPartialCoverage() throws Exception {
        var client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("""
            {"results":[{"vulns":[{"id":"TEST-2026-1"}]}]}
            """);
        var result = new OsvDependencyScanner(new ObjectMapper(), client).scan("package-lock.json", LOCK);
        assertEquals(1, result.findings().size());
        assertTrue(result.findings().getFirst().evidence().contains("example@1.0.0"));
        assertTrue(result.coverage().contains("Cobertura parcial"));
    }

    @Test
    void skipsUnsupportedFormatWithoutNetwork() {
        var client = mock(HttpClient.class);
        var result = new OsvDependencyScanner(new ObjectMapper(), client)
                .scan("package-lock.json", "{\"lockfileVersion\":1}");
        assertTrue(result.findings().isEmpty());
        assertTrue(result.coverage().contains("formato npm 2 ou 3"));
        verifyNoInteractions(client);
    }
}
