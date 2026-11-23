package br.com.goodware.model;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
public record AnalysisResult(String id, String name, String status, String sha256,
 Instant createdAt, int filesAnalyzed, int critical, int high, int medium, int low,
 List<Finding> findings, List<FileReport> files, List<String> warnings,
 String engineVersion, String catalogVersion, int signatureCount, long durationMs) {

 public record RiskAssessment(int level, String label, String reason) {}

 @JsonProperty(value = "riskAssessment", access = JsonProperty.Access.READ_ONLY)
 public RiskAssessment riskAssessment() {
  if (!"COMPLETED".equals(status)) return null;
  if (critical > 0) return new RiskAssessment(5, "Risco crítico", "Há achados de severidade crítica que exigem revisão prioritária.");
  if (high > 0) return new RiskAssessment(4, "Risco alto", "A maior severidade identificada foi alta.");
  if (medium > 0) return new RiskAssessment(3, "Possível ameaça", "A maior severidade identificada foi média. Confira as evidências antes de executar o projeto.");
  if (low > 0) return new RiskAssessment(2, "Estrutura frágil", "Os achados são de baixa severidade e merecem revisão.");
  return new RiskAssessment(1, "Nenhum indício encontrado", "As verificações executadas não geraram achados. Consulte a cobertura do relatório.");
 }
}
