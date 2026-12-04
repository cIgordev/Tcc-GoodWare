package br.com.goodware.engine;

import br.com.goodware.model.Finding;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public final class OsvDependencyScanner {
    private static final URI ENDPOINT = URI.create("https://api.osv.dev/v1/querybatch");
    private static final int MAX_PACKAGES = 200;
    private static final int MAX_RESULTS = 100;
    private final ObjectMapper json;
    private final HttpClient client;

    @Autowired
    public OsvDependencyScanner(ObjectMapper json) {
        this(json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
    }

    OsvDependencyScanner(ObjectMapper json, HttpClient client) {
        this.json = json;
        this.client = client;
    }

    public record Result(List<Finding> findings, String coverage) {}
    private record PackageVersion(String name, String version) {}

    public static boolean isLockfile(String path) {
        return path.equals("package-lock.json") || path.endsWith("/package-lock.json");
    }

    public Result scan(String path, String content) {
        try {
            JsonNode lock = json.readTree(content);
            if (lock == null || !lock.isObject()) return skipped("package-lock.json inválido.");
            int version = lock.path("lockfileVersion").asInt();
            JsonNode packages = lock.path("packages");
            if ((version != 2 && version != 3) || !packages.isObject()) {
                return skipped("O OSV requer package-lock.json no formato npm 2 ou 3.");
            }
            var selected = new LinkedHashSet<PackageVersion>();
            boolean partial = false;
            var entries = packages.fields();
            while (entries.hasNext()) {
                var entry = entries.next();
                int nodeModules = entry.getKey().lastIndexOf("node_modules/");
                if (nodeModules < 0) continue;
                String name = entry.getKey().substring(nodeModules + "node_modules/".length());
                JsonNode value = entry.getValue();
                String resolved = value.path("resolved").asText();
                String number = value.path("version").asText();
                if (value.path("link").asBoolean() || !name.matches("@?[a-z0-9][a-z0-9._-]{0,100}(/[a-z0-9][a-z0-9._-]{0,100})?")
                        || !number.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][a-zA-Z0-9.+-]+)?") || number.length() > 80
                        || !resolved.startsWith("https://registry.npmjs.org/")
                        || !value.path("name").asText(name).equals(name)) {
                    partial = true;
                    continue;
                }
                var key = new PackageVersion(name, number);
                if (selected.size() == MAX_PACKAGES && !selected.contains(key)) {
                    partial = true;
                    continue;
                }
                selected.add(key);
            }
            if (selected.isEmpty()) return skipped("Nenhuma dependência elegível do registro público npm encontrada pelo OSV.");
            var dependencies = List.copyOf(selected);
            var queries = dependencies.stream().map(dep -> Map.of("package",
                    Map.of("ecosystem", "npm", "name", dep.name()), "version", dep.version())).toList();
            var request = HttpRequest.newBuilder(ENDPOINT).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("queries", queries))))
                    .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body().length() > 1_000_000) {
                return skipped("Consulta ao OSV indisponível ou resposta acima do limite.");
            }
            JsonNode results = json.readTree(response.body()).path("results");
            if (!results.isArray() || results.size() != dependencies.size()) {
                return skipped("O OSV não retornou uma resposta válida para as dependências.");
            }
            var findings = new ArrayList<Finding>();
            for (int i = 0; i < dependencies.size(); i++) {
                var dep = dependencies.get(i);
                JsonNode result = results.get(i);
                partial |= result.hasNonNull("next_page_token");
                for (JsonNode vuln : result.path("vulns")) {
                    String id = vuln.path("id").asText();
                    if (!id.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,79}") || findings.size() == MAX_RESULTS) {
                        partial = true;
                        continue;
                    }
                    findings.add(Evidence.finding("GW-OSV-" + id, "DEPENDENCY_ADVISORY", "MEDIUM", "HIGH",
                            "Aviso OSV para " + dep.name(), path, null, dep.name() + "@" + dep.version() + " · " + id,
                            "A versão declarada corresponde ao aviso. Severidade média é a prioridade de triagem do GoodWare.",
                            "Consulte https://osv.dev/vulnerability/" + id + " para verificar impacto e versões corrigidas."));
                }
            }
            return new Result(findings.stream().distinct().toList(), "OSV consultado para " + dependencies.size()
                    + " dependências npm." + (partial ? " Cobertura parcial: entradas ou avisos foram omitidos." : ""));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return skipped("Consulta ao OSV interrompida.");
        } catch (IOException ex) {
            return skipped("Consulta ao OSV indisponível ou package-lock.json inválido.");
        }
    }

    private static Result skipped(String reason) {
        return new Result(List.of(), reason);
    }
}
