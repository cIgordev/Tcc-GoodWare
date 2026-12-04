package br.com.goodware.engine;

import br.com.goodware.model.Finding;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public final class OsvDependencyScanner {
    private static final URI ENDPOINT = URI.create("https://api.osv.dev/v1/querybatch");
    private static final int MAX_PACKAGES = 200;
    private static final int MAX_RESULTS = 100;
    private static final int MAX_REGISTRY_CHECKS = 20;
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
        Result registry = skipped("");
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
            registry = checkRegistry(path, dependencies);
            var queries = dependencies.stream().map(dep -> Map.of("package",
                    Map.of("ecosystem", "npm", "name", dep.name()), "version", dep.version())).toList();
            var request = HttpRequest.newBuilder(ENDPOINT).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("queries", queries))))
                    .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body().length() > 1_000_000) {
                return withRegistry(registry, List.of(), "Consulta ao OSV indisponível ou resposta acima do limite.");
            }
            JsonNode results = json.readTree(response.body()).path("results");
            if (!results.isArray() || results.size() != dependencies.size()) {
                return withRegistry(registry, List.of(), "O OSV não retornou uma resposta válida para as dependências.");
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
                    boolean malicious = id.matches("MAL-[0-9]{4}-[0-9]+");
                    findings.add(Evidence.finding("GW-OSV-" + id, "DEPENDENCY_ADVISORY", malicious ? "HIGH" : "MEDIUM", "HIGH",
                            (malicious ? "Versão sinalizada como maliciosa pelo OSV: " : "Aviso OSV para ") + dep.name(),
                            path, null, dep.name() + "@" + dep.version() + " · " + id,
                            malicious ? "O aviso classifica esta versão da dependência como maliciosa. O arquivo local não foi verificado por assinatura."
                                    : "A versão declarada corresponde ao aviso. Severidade média é a prioridade de triagem do GoodWare.",
                            "Consulte https://osv.dev/vulnerability/" + id + " para verificar impacto e versões corrigidas."));
                }
            }
            return withRegistry(registry, findings, "OSV consultado para " + dependencies.size()
                    + " dependências npm." + (partial ? " Cobertura parcial: entradas ou avisos foram omitidos." : ""));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return withRegistry(registry, List.of(), "Consulta ao OSV interrompida.");
        } catch (IOException ex) {
            return withRegistry(registry, List.of(), "Consulta ao OSV indisponível ou package-lock.json inválido.");
        }
    }

    private Result checkRegistry(String path, List<PackageVersion> dependencies) {
        var checked = dependencies.stream().limit(MAX_REGISTRY_CHECKS).toList();
        var requests = new ArrayList<CompletableFuture<Integer>>();
        for (var dep : checked) {
            String name = URLEncoder.encode(dep.name(), StandardCharsets.UTF_8);
            String version = URLEncoder.encode(dep.version(), StandardCharsets.UTF_8);
            var request = HttpRequest.newBuilder(URI.create("https://registry.npmjs.org/" + name + "/" + version))
                    .timeout(Duration.ofSeconds(3)).GET().build();
            requests.add(client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .thenApply(HttpResponse::statusCode).completeOnTimeout(0, 3, TimeUnit.SECONDS)
                    .exceptionally(error -> 0));
        }
        var findings = new ArrayList<Finding>();
        int unavailable = 0;
        for (int i = 0; i < checked.size(); i++) {
            var dep = checked.get(i);
            int status = requests.get(i).join();
            if (status == 404) {
                findings.add(Evidence.finding("GW-NPM-VERSION-NOT-FOUND", "SUSPICIOUS_INDICATOR", "MEDIUM", "MEDIUM",
                        "Versão não encontrada no npm público: " + dep.name(), path, null,
                        dep.name() + "@" + dep.version() + " · registro npm respondeu HTTP 404",
                        "A versão não está disponível no registro consultado. Pode ser erro de nome ou versão, remoção ou restrição de acesso.",
                        "Confira nome, versão e origem no manifest antes de instalar. Use uma dependência de origem confiável."));
            } else if (status != 200) {
                unavailable++;
            }
        }
        return new Result(List.copyOf(findings), "Registro npm: " + (checked.size() - unavailable)
                + " de " + dependencies.size() + " versões consultadas com resposta conclusiva."
                + (unavailable > 0 || checked.size() < dependencies.size() ? " Cobertura parcial." : ""));
    }

    private static Result withRegistry(Result registry, List<Finding> osvFindings, String osvCoverage) {
        var combined = new ArrayList<>(osvFindings);
        combined.addAll(registry.findings());
        return new Result(combined.stream().distinct().toList(),
                (registry.coverage().isEmpty() ? "" : registry.coverage() + " ") + osvCoverage);
    }

    private static Result skipped(String reason) {
        return new Result(List.of(), reason);
    }
}
