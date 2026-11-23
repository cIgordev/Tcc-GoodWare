# GoodWare — recuperação do TCC

Este pacote contém o frontend integrado, a API Spring Boot para Java 21, o JAR e o Dockerfile. A aplicação usa Supabase Auth para login e PostgreSQL para guardar os relatórios.

## Parecer de risco

A API deriva o parecer da maior severidade entre os achados em análises concluídas. O mesmo parecer aparece no painel, no relatório e no JSON exportado. A cobertura distingue arquivos analisados como texto, parciais e verificados só por hash.

| Nível | Parecer | Critério |
| --- | --- | --- |
| 1 | Nenhum indício encontrado | Zero achados nas verificações executadas |
| 2 | Estrutura frágil | Maior severidade baixa |
| 3 | Possível ameaça | Maior severidade média |
| 4 | Risco alto | Maior severidade alta |
| 5 | Risco crítico | Maior severidade crítica |

A análise é estática e limitada às regras e ao catálogo disponíveis. O catálogo de assinaturas reais ainda está vazio. O nível expressa o resultado da triagem.

## Banco novo

O projeto `goodware-tcc` de São Paulo já recebeu o instalador e tem as quatro tabelas com proteção por usuário. Para esse projeto, comece pelo passo 2.

1. Em um projeto Supabase novo, execute uma vez `supabase/instalar.sql` com acesso administrativo. O script cria as tabelas, o isolamento por dono e o login restrito `goodware_app`. Ele não restaura dados do projeto anterior. A migração V5 foi mantida no código como referência para a base antiga. O instalador novo não altera a função de plataforma usada naquela migração.
2. Defina a senha do login restrito com o comando interativo `\password goodware_app` em uma conexão administrativa via `psql`. Guarde a senha apenas no ambiente do servidor.
3. No painel Supabase, obtenha a URL do projeto, a chave pública, o endereço de conexão e o certificado CA. Use conexão direta, ou o Session pooler na porta 5432 em redes IPv4. Para o Session pooler, o usuário dedicado usa o formato `goodware_app.<project-ref>`.
4. Configure as variáveis de `.env.example`. O acesso do servidor usa TLS com validação do certificado e do host. Mantenha `GOODWARE_MIGRATE=false` após o instalador. O runtime usa `goodware_app`.
5. Com Java 21, rode `java -jar dist/goodware-backend-1.0.0.jar` e abra `http://localhost:8080`. Crie e confirme uma conta de teste no mesmo projeto Supabase. Envie `examples/projeto-seguro.zip`, reabra o relatório no histórico e verifique com uma segunda conta que o registro é privado.

## Render

Publique como Web Service Docker a partir do repositório que contém este diretório. Configure as variáveis da API e do PostgreSQL no serviço, o perfil `public`, a origem HTTPS exata e o proxy confiável. Cadastre o certificado como arquivo no Render e informe seu caminho em `GOODWARE_DB_SSL_ROOT_CERT` (por exemplo, `/etc/secrets/supabase-ca.crt`). O JAR usa a porta `PORT` definida pelo Render. Use `/api/health` para checar a resposta HTTP e faça um upload real para verificar o banco. Configure a URL pública no Supabase Auth para o fluxo de confirmação por e-mail.

## Validação desta versão

- As migrações originais e o isolamento por usuário foram testados em PostgreSQL/WASM local.
- Uma verificação HTTP carregou a página integrada, autenticou dois usuários de teste com um provedor simulado e verificou upload ZIP, gravação, reabertura do relatório e bloqueio de acesso pela segunda conta.
- O navegador foi testado localmente desde a tela de login até a reabertura pelo painel, com login simulado, upload ZIP real e banco PostgreSQL/WASM.
- No Supabase remoto, as tabelas, RLS e permissões do usuário restrito foram verificadas. A validação da conexão JDBC real, o Supabase Auth real e o deploy HTTPS ainda estão pendentes.
