package br.com.goodware.service;
import br.com.goodware.engine.*;
import br.com.goodware.model.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.Semaphore;

@Service
public class AnalysisService {
 private static final int MAX_TEXT=2*1024*1024;
 private final br.com.goodware.persistence.AnalysisRepository repository;
 private final Semaphore gate=new Semaphore(1);
 private final StaticRuleService rules;
 private final SignatureService signatures;
 private final OsvDependencyScanner osv;
 public AnalysisService(StaticRuleService rules,SignatureService signatures,br.com.goodware.persistence.AnalysisRepository repository,OsvDependencyScanner osv){this.rules=rules;this.signatures=signatures;this.repository=repository;this.osv=osv;}
 public AnalysisResult analyze(MultipartFile multipart) throws IOException {
  return analyze(multipart,false);
 }
 public AnalysisResult analyze(MultipartFile multipart, boolean checkOsv) throws IOException {
  if(!gate.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Uma análise está em andamento. Aguarde e tente novamente.");
  long started=System.nanoTime(),deadline=started+30_000_000_000L;
  String analysisId=null;
  Instant createdAt=Instant.now();
  try {
   if(multipart.isEmpty())throw new ScanException("Envie um arquivo não vazio.");
   String originalName=Optional.ofNullable(multipart.getOriginalFilename()).orElse("");
   String name=originalName.replace('\\','/');
   name=name.substring(name.lastIndexOf('/')+1);
   boolean zip=name.toLowerCase(Locale.ROOT).endsWith(".zip");
   String uploadLanguage=language(name);
   if(!zip && uploadLanguage.equals("binary"))throw new ScanException("Envie um ZIP ou um arquivo de texto de formato suportado.");
   int limit=zip?SafeZipReader.MAX_UPLOAD:MAX_TEXT;
   String sizeError=zip?"O ZIP excede 100 MiB.":"O arquivo de texto excede 2 MiB.";
   if(multipart.getSize()>limit)throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,sizeError);
   byte[] content;
   try(InputStream in=multipart.getInputStream()) {content=in.readNBytes(limit+1);}
   if(content.length>limit)throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,sizeError);
   String fileName=displayName(name);
   if(fileName.isBlank() || fileName.equals(".") || fileName.equals(".."))throw new ScanException("Nome de arquivo inválido.");
   String uploadHash=Hashes.sha256(content);
   analysisId=UUID.randomUUID().toString();
   repository.start(analysisId,fileName,uploadHash,content.length,createdAt);
   List<Finding> findings=new ArrayList<>();
   if(zip)findings.addAll(signatures.scanHash("[pacote ZIP]",uploadHash));
   List<FileReport> files=new ArrayList<>();
   Map<String,String> npmLock=new LinkedHashMap<>();
   SafeZipReader.Visitor inspect=(path,bytes) -> {
    SafeZipReader.checkTime(deadline);
    String hash=Hashes.sha256(bytes),language=zip?language(path):uploadLanguage,status="HASH_ONLY",note="Tipo sem regras textuais; verificação SHA-256 realizada.";
    int before=findings.size();findings.addAll(signatures.scanHash(path,hash));
    if(!language.equals("binary")) {
     if(bytes.length>MAX_TEXT)note="Texto acima de 2 MiB; apenas SHA-256.";
     else {
      try {
       String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
       if(text.indexOf('\0')>=0)note="Conteúdo binário detectado; apenas SHA-256.";
       else {
        if(checkOsv && npmLock.isEmpty() && OsvDependencyScanner.isLockfile(path))npmLock.put(path,text);
        findings.addAll(rules.scanText(path,language,text));findings.addAll(signatures.scanText(path,text));
        boolean longLines=text.lines().anyMatch(l -> l.length()>4096);
        status=longLines?"PARTIAL":"TEXT_SCANNED";
        note=longLines?"Linhas acima de 4096 caracteres omitidas nas regras por linha.":"Regras por extensão e indicadores aplicados; cobertura heurística limitada.";
       }
      } catch(CharacterCodingException ex) {note="Codificação não UTF-8; apenas SHA-256.";}
     }
    }
    if(!zip && status.equals("HASH_ONLY"))throw new ScanException("Envie um arquivo de texto UTF-8 válido.");
    if(findings.size()>1000)throw new ScanException("Limite de 1000 achados excedido. Divida o projeto.");
    files.add(new FileReport(path,bytes.length,hash,language,status,note,findings.size()-before));
    SafeZipReader.checkTime(deadline);
   };
   if(zip)new SafeZipReader().read(content,inspect,deadline);
   else inspect.accept(fileName,content);
   if(files.isEmpty())throw new ScanException("O ZIP contém somente diretórios.");
   List<String> warnings=new ArrayList<>(List.of("Nenhum achado não garante segurança. Heurísticas não comprovam exploração ou malware.",
    "Análise sem execução nem instalação de dependências. ZIPs internos não são abertos.",
    "Relatórios persistidos no banco PostgreSQL; exclusão manual pelo proprietário."));
   if(signatures.size()==0)warnings.add("Catálogo de ameaças vazio: nenhum hash ou endereço será classificado como ameaça conhecida.");
   if(files.stream().anyMatch(f -> !f.status().equals("TEXT_SCANNED")))warnings.add("Cobertura parcial: consulte o inventário de arquivos e os motivos.");
   warnings.add("Verificação Maven local limitada ao log4j-core declarado e ao aviso CVE-2021-44228.");
   if(checkOsv) {
    if(npmLock.isEmpty())warnings.add("OSV: nenhum package-lock.json legível encontrado.");
    else if(deadline-System.nanoTime()<9_000_000_000L)warnings.add("OSV: tempo restante insuficiente para a consulta.");
    else for(var lock:npmLock.entrySet()) {
     var checked=osv.scan(lock.getKey(),lock.getValue());
     int available=1000-findings.size();
     var additional=checked.findings().stream().limit(available).toList();
     findings.addAll(additional);
     warnings.add(checked.coverage());
     if(additional.size()<checked.findings().size())warnings.add("OSV: alguns avisos ficaram fora do limite de achados.");
     if(files.stream().filter(f->OsvDependencyScanner.isLockfile(f.path())).count()>1)
      warnings.add("OSV: somente o primeiro package-lock.json legível foi consultado.");
     files.replaceAll(f->f.path().equals(lock.getKey()) ? new FileReport(f.path(),f.size(),f.sha256(),
      f.language(),f.status(),f.note()+" "+checked.coverage(),f.findings()+additional.size()) : f);
    }
   }
   AnalysisResult result=new AnalysisResult(analysisId,fileName,"COMPLETED",uploadHash,createdAt,
    files.size(),count(findings,"CRITICAL"),count(findings,"HIGH"),count(findings,"MEDIUM"),count(findings,"LOW"),List.copyOf(findings),List.copyOf(files),List.copyOf(warnings),
    "1.0.0",signatures.version(),signatures.size(),(System.nanoTime()-started)/1_000_000);
   repository.complete(result);
   return result;
  } catch(IOException | RuntimeException ex) {
   if(analysisId!=null) {try {repository.fail(analysisId);}catch(RuntimeException persistenceFailure) {
    throw new org.springframework.dao.DataAccessResourceFailureException("Não foi possível registrar o resultado da análise.");
   }}
   throw ex;
  } finally {gate.release();}
 }
 private int count(List<Finding> f,String severity){return (int)f.stream().filter(x -> x.severity().equals(severity)).count();}
 public List<AnalysisResult> list(){repository.recover();return repository.list(0,30);}
 public Map<String,Object> history(int page,int size){
  if(page<0 || page>100000 || size<1 || size>100)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Página ou tamanho inválido (1 a 100).");
  repository.recover();
  return Map.of("items",repository.list(page,size),"page",page,"size",size,"total",repository.count());
 }
 public Map<String,Object> state(String id){var state=repository.state(id);if(state.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Análise não encontrada.");return state;}
 public List<Map<String,Object>> summary(String id){state(id);return repository.summary(id);}
 public Optional<AnalysisResult> findById(String id){return repository.find(id);}
 public Optional<AnalysisResult> findBySha256(String hash){return repository.byHash(hash);}
 public boolean delete(String id){
  var state=repository.state(id);
  if("RUNNING".equals(state.get("status")))throw new ResponseStatusException(HttpStatus.CONFLICT,"A análise ainda está em execução.");
  return repository.delete(id);
 }
 private String displayName(String name){String s=name.replaceAll("[\\p{Cntrl}\\p{Cf}/\\\\]","_");return s.substring(0,Math.min(s.length(),160));}
 public static String language(String path) {
  String name=path.substring(path.lastIndexOf('/')+1).toLowerCase(Locale.ROOT);
  if(name.equals(".env") || name.startsWith(".env.") || name.equals("dockerfile") || name.equals("requirements.txt"))return "config";
  String ext=name.contains(".")?name.substring(name.lastIndexOf('.')+1):"";
  return switch(ext) {
   case "java" -> "java";case "js","jsx","mjs","cjs" -> "javascript";case "ts","tsx" -> "typescript";
   case "py" -> "python";case "php" -> "php";case "rb" -> "ruby";case "go" -> "go";case "cs" -> "csharp";
   case "c","h","cpp","hpp" -> "cpp";case "sh","bat","cmd" -> "shell";case "ps1" -> "powershell";
   case "json","xml","yml","yaml","properties","env","conf","config","txt","sql","html","htm","pem","key" -> "config";
   default -> "binary";
  };
 }
}
