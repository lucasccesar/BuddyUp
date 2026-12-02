# Arquitetura do backend

O BuddyUp usa um monólito modular Spring Boot. Os módulos são pacotes de primeiro nível em `com.buddyup.api` e são publicados como uma única aplicação. As declarações em `package-info.java` indicam quais dependências diretas são permitidas.

| Módulo | Responsabilidade |
| --- | --- |
| `accounts` | Contas, identidade, sessões e perfis |
| `catalog` | Jogos, modos, regras de compatibilidade e importação |
| `matchmaking` | Vagas, disponibilidade, candidaturas, convites e renovações |
| `chat` | Conversas, mensagens e retenção |
| `social` | Amizades e bloqueios |
| `notifications` | Caixa de avisos, preferências e push |
| `recognition` | Categorias e elogios |
| `moderation` | Denúncias, evidências, restrições e auditoria |
| `metrics` | Aceites, vagas preenchidas e agregações |

## Comunicação entre módulos

- Coloque a API exposta, seus tipos de entrada e saída e os eventos públicos no pacote raiz do módulo. Um consumidor pode, por exemplo, importar `com.buddyup.api.catalog.GameCatalog` quando o Catálogo publicar esse contrato.
- Coloque controllers, entidades JPA, repositórios e implementações em subpacotes internos do módulo. Cada módulo grava os dados sob sua responsabilidade. Para consultar ou acionar outro módulo, use a API exposta por ele. Para reagir a uma mudança, consuma um evento público.
- Declare o fornecedor da API ou do evento em `allowedDependencies` no módulo consumidor. O teste `ModuleBoundariesTest` executa o Spring Modulith para detectar acessos a internos, dependências fora da lista e ciclos.

### Atualizações em tempo real

A #48 valida SSE com eventos ordenados por recurso no PostgreSQL. Instâncias independentes podem entregar o mesmo fluxo e retomar a leitura a partir do cursor obtido em qualquer instância. Consulte a decisão técnica, as regras de acesso e o teste reproduzível no [guia de tempo real](tempo-real.md).

O módulo `chat` grava alterações de mensagens e avanços da confirmação de leitura na mesma transação que seus avisos, em uma sequência única por conversa. As inscrições têm duração de 60 segundos por conexão e podem reconectar com o cursor anterior. `buddyup.chat.max-streams` limita a quantidade simultânea por instância, com padrão de 128. `buddyup.chat.poll-ms` define o intervalo de consulta, com padrão de um segundo. A tarefa periódica de limpeza usa lotes com `SKIP LOCKED` e roda a cada minuto por padrão (`buddyup.chat.cleanup-ms`). Consulte a janela de acesso e o modelo de persistência em [Chat de Encontros](chat.md).

## Persistência e migrações

- Spring Data JPA com Hibernate é o padrão para repositórios. O Hibernate roda com `ddl-auto=validate`. O Flyway aplica as mudanças de estrutura antes da validação do Hibernate.
- A migração `V1__create_buddyup_schema.sql` cria o esquema `buddyup` em PostgreSQL vazio. As tabelas de domínio entram nas entregas dos módulos donos. O Hibernate usa `buddyup` como esquema padrão e o Flyway guarda o histórico em `public.flyway_schema_history`. Qualifique tabelas com `buddyup.` ao escrever SQL nas migrações ou consultas nativas.
- Adicione SQL em `backend/src/main/resources/db/migration/` com o nome `V<número>__<descrição_em_inglês>.sql`. Corrija migrações já aplicadas por meio de uma nova versão. Inclua a migração e os testes no PR da mudança.
- Rode `./mvnw verify` em `backend/` ou `.\mvnw.cmd verify` no Windows. Com o Docker ativo, o teste inicia a aplicação com um PostgreSQL vazio e temporário, verifica a migração registrada no Flyway e confirma a resposta HTTP de saúde do banco.

### Cargos internos

A migração `V8__create_staff_roles_and_audit.sql` cria os vínculos de cargo por conta e a auditoria de mudanças. `StaffAuthorization` verifica a permissão da conta autenticada no servidor. A alteração bloqueia as contas do autor e do destino na ordem dos UUIDs antes de revalidar a sessão, consumir a prova e gravar cargos e auditoria. A chave primária de `account_staff_role` dá suporte à consulta dos cargos da sessão.

Em moderação, abrir uma evidência bloqueia a conta do autor do acesso antes de conferir o cargo. Isso ordena o acesso e uma eventual revogação concorrente. A mesma transação mantém a denúncia disponível, lê a cópia e grava a justificativa. A fila usa a data e o identificador para paginar e retorna resumos das denúncias. Consulte o modelo e os prazos em [Denúncias e evidências](moderacao.md).

Aplicar uma medida usa o bloqueio compartilhado do catálogo e as contas envolvidas na ordem dos UUIDs. A suspensão publica `AccountSuspended` dentro da transação para encerrar encontros. Ocultar uma mensagem usa o bloqueio da conversa e reaproveita o formato de mensagem indisponível na API. A medida, seus efeitos e o registro de auditoria são confirmados juntos.

Relatos de falta usam `MatchmakingConnections` para verificar o aceite e `ChatEvidence` para preservar revisões anexadas. A V24 garante unicidade de relato por participante e interação e liga a evidência à mesma interação e autoria da captura. Contestação, triagem e decisão serializam a escrita na linha do caso. Moderação publica `NoShowNoticeRequested` na mesma transação que cria ou decide o caso. Notificações grava o aviso pelo destinatário, caso e etapa. [Relatos de falta](moderacao.md#relatos-de-falta)

### Identidades de login externas

A migração `V18__create_social_sign_in.sql` guarda um vínculo único por par de provedor e identificador e um vínculo por provedor em cada conta. O PostgreSQL registra o canal, os resumos criptográficos dos segredos de cada fluxo e das provas, os prazos e a identidade verificada. O código do provedor é validado fora da transação, depois de consumir o fluxo. O serviço usa as chaves públicas dos provedores para verificar a assinatura e confere emissor, destinatário, nonce e validade.

O login e o vínculo adquirem um bloqueio da identidade antes de bloquear a conta. A remoção e a configuração de senha usam o bloqueio da conta para preservar pelo menos um método de acesso. A criação de conta, o vínculo e a emissão de sessão ocorrem na mesma transação. Consulte o [fluxo de login com Google e Apple](autenticacao-e-sessoes.md#login-com-google-e-apple-no-backend).

### Exclusão de conta

O comando bloqueia a conta e consome a prova `DELETE_ACCOUNT` antes de apagar o perfil, as credenciais, os vínculos e as permissões internas. A linha `DELETED` guarda o ID e o instante necessários para manter as referências históricas. `AccountDeleted` encerra as atividades afetadas e remove os avisos da própria conta na mesma transação. Consulte as [regras de exclusão de conta](autenticacao-e-sessoes.md#exclusão-de-conta).

### Publicações pontuais

A migração `V7__create_spot_publications.sql` liga publicação a conta e modo do catálogo. As posições preservam os IDs usados pelas candidaturas e guardam os requisitos de cada publicação. Uma posição removida da edição deixa de aparecer na publicação e mantém seu vínculo histórico. Modos referenciados devem permanecer no catálogo para preservar esse histórico.

O PostgreSQL garante uma publicação `OPEN` por autor e jogo com um índice único parcial. Consultas e comandos avaliam `expiresAt` mesmo antes de gravar `EXPIRED`. Ao criar uma nova publicação, o serviço grava a expiração da publicação anterior vencida na mesma transação. Edição e encerramento bloqueiam a linha da publicação até concluir as alterações nas posições e candidaturas.

### Amizades

A migração `V9__create_friendships.sql` vincula um pedido a duas contas. O PostgreSQL ordena os IDs do par em colunas geradas e aplica um índice único aos estados `PENDING` e `ACCEPTED`. O mesmo par pode criar um novo pedido após recusa, cancelamento ou remoção. As consultas paginadas usam índices por remetente e destinatário, com data e ID como chaves de ordenação.

O módulo `social` usa `ActivePlayers` para bloquear as contas ativas em ordem de ID dentro da transação. Os comandos de transição bloqueiam o pedido depois das contas e verificam o estado antes de gravar, para que aceite, recusa e cancelamento concorrentes não se sobrescrevam. As regras de visibilidade e transição estão no [guia de amizades](amizades.md).

O comando de bloqueio adquire as duas contas com `FOR NO KEY UPDATE` na mesma ordem usada por convites e pelos demais comandos do par. O módulo Social grava `account_block` e atualiza a amizade. Encontros recebe `PlayerBlocked` na mesma transação e encerra apenas candidaturas e convites pendentes do par. A V23 indexa essas buscas e reaproveita a projeção bilateral de bloqueios da V14.

Encontros publica `FriendActivityOpened` na criação. Notificações grava a caixa dos amigos em lote usando a projeção de amizades aceitas. O aviso guarda o ID do vínculo e usa a chave única por destinatário, tipo, recurso e ciclo inicial. As preferências e os dispositivos da audiência são consultados em lote. A entrega revalida o vínculo e a atividade antes do envio.

### Disponibilidade e convites pontuais

A migração `V10__create_spot_availabilities_and_invitations.sql` liga cada item a uma conta e a um jogo do catálogo. O índice único parcial mantém um item ativo por conta e jogo. O convite referencia a conta que declarou a disponibilidade e, quando vinculado a uma vaga, a posição da mesma publicação. Índices parciais localizam convites pendentes por destinatário, disponibilidade e publicação.

Comandos de disponibilidade e convite bloqueiam as contas ativas em ordem de ID. Quando há vaga, o serviço bloqueia a publicação em seguida, revalida a elegibilidade e ocupa a posição com uma condição de capacidade no PostgreSQL. O bloqueio da conta destinatária também serializa dois aceites da mesma pessoa em publicações diferentes. A publicação, o convite aceito e os encerramentos relacionados são gravados na mesma transação. Consulte as [regras dos convites pontuais](proposta-pd-12-encontros.md#disponibilidade-e-convites-pontuais-no-backend).

### Recrutamento recorrente

A migração `V11__create_recurring_recruitment.sql` cria as tabelas `recruitment_publication`, `recruitment_publication_position`, `recruitment_application` e `recruitment_application_position`. As instâncias que ainda executam a versão anterior conservam os índices e vínculos das publicações pontuais. Os dois fluxos usam as mesmas regras de edição e ocupação de posições no backend, com consultas restritas às tabelas do respectivo fluxo.

O índice único parcial permite um recrutamento aberto por autor e jogo. Outro índice garante uma candidatura pendente ou aceita por pessoa em cada anúncio. O PostgreSQL vincula a posição ocupada a uma opção escolhida na candidatura. O aceite bloqueia as contas em ordem de ID e depois a publicação. A gravação do aceite, da ocupação e dos encerramentos ocorre na mesma transação. O serviço busca em lote os perfis dos candidatos afetados. Consulte as [regras do recrutamento recorrente](proposta-pd-12-encontros.md#recrutamento-recorrente-no-backend).

### Disponibilidade e convites para equipes

A migração `V12__create_recurring_availabilities_and_invitations.sql` acrescenta `recruitment_availability` e `recruitment_invitation`. As tabelas pontuais continuam disponíveis durante o deploy. O índice parcial garante uma disponibilidade recorrente ativa por jogador e jogo. As chaves estrangeiras vinculam o convite ao destinatário da disponibilidade e à posição da publicação. O PostgreSQL limita o prazo próprio a 72 horas.

O aceite bloqueia remetente e destinatário em ordem de ID antes de bloquear a publicação. Encerramentos de convites em lote adquirem os bloqueios dos registros em ordem de ID. O índice por jogador e jogo permite localizar as disponibilidades históricas para fechar os convites relacionados ao mesmo jogo. O fluxo reaproveita a ocupação e a revalidação de candidaturas do recrutamento. Consulte as [regras dos convites para equipes](proposta-pd-12-encontros.md#disponibilidade-e-convites-para-equipes-no-backend).

### Aceite e reabertura de vagas pontuais

A migração `V13__enable_spot_applications_and_notices.sql` armazena o vencimento de cada candidatura pontual e vincula a posição ocupada a uma opção da própria candidatura. Os campos adicionados aceitam nulo durante a atualização. Registros anteriores recebem o vencimento da publicação. Um índice parcial garante uma candidatura ativa por candidato e publicação. Outro índice localiza pedidos fechados por lotação para reconfirmação.

O backend bloqueia as contas antes da publicação e serializa a criação de nova vaga com a reabertura por saída. A liberação da posição, a reabertura e a reconfirmação são gravadas na mesma transação. Perfis e contas elegíveis são consultados em lote. O módulo de notificações registra os avisos em `activity_notice` na mesma transação, com uma chave única por destinatário, tipo, interação e revisão. Consulte as [regras de candidatura e reabertura pontual](proposta-pd-12-encontros.md#candidaturas-e-reabertura-pontual-no-backend).

A V22 acrescenta a leitura do aviso, preferências por tipo, vínculos de push com sessões nativas e o estado da entrega por aviso e dispositivo. O código grava o aviso e agenda as entregas na transação que gera a atividade. O worker faz a transmissão externa fora dessa transação. Quando o Expo aceita um envio, a gravação do ticket e o agendamento do recibo são confirmados juntos. [Notificações](notificacoes.md)

### Consultas de Encontros

A migração `V14__support_matchmaking_queries.sql` expõe projeções de leitura para contas ativas, idiomas, jogos do perfil, catálogo ativo e bloqueios. `account_block` registra o sentido do bloqueio, e a projeção de visibilidade permite consultar qualquer sentido. A ordenação e os filtros da descoberta ficam no PostgreSQL, com índices parciais por fluxo e por jogo. O histórico consulta cada origem por dono ou participante e busca apenas uma página de resumos.

As publicações guardam `finished_at` quando lotam, encerram ou expiram. Reabrir limpa esse instante. A recusa e o cancelamento do convite passam a guardar o instante no campo interno `closed_at`, com o mesmo formato público do detalhe. Na atualização, uma publicação lotada usa o último aceite conhecido. Registros antigos sem uma data de encerramento recuperável usam o prazo original ou o instante da migração, o que ocorrer primeiro. As colunas novas são opcionais durante a atualização do backend. Consulte as [regras da Home, descoberta e atividades](proposta-pd-12-encontros.md#home-descoberta-e-atividades-no-backend).

### Elogios por conexão

A migração `V15__add_connection_compliments.sql` vincula as categorias ao jogo e garante uma submissão por participante e interação. A seleção de categorias tem chaves estrangeiras para o jogo da submissão e para as categorias. O perfil usa um índice por destinatário e agrega os totais no PostgreSQL.

O envio bloqueia as duas contas em ordem de ID e relê a interação antes de gravar. A mesma ordem é usada na saída e pelo trabalhador do lembrete. A tarefa é gravada na transação do aceite e tem uma chave por interação. A V15 agenda também as conexões aceitas que ainda estão no prazo. Ao executar, a tarefa revalida a elegibilidade e registra o aviso interno com deduplicação por destinatário. Consulte as [regras de elogios por conexão](reconhecimento.md).

### Lotes e desativação do catálogo

A migração `V16__stage_catalog_imports.sql` guarda a prévia, os erros, o hash da planilha e a revisão do catálogo. A preparação compara os dados em tabelas temporárias sob um bloqueio compartilhado. A confirmação exige a mesma revisão, reaproveita os dados validados e grava o histórico. O SQL usa os tipos e chaves primárias das 17 tabelas de referência e limita a entrada a essas tabelas.

O catálogo usa um bloqueio exclusivo para aplicar atualizações e desativar modos. Criação e reabertura de publicação adquirem o bloqueio compartilhado antes das contas e da publicação, para impedir a abertura de uma vaga durante a desativação do modo. O evento de desativação chega a Encontros na mesma transação e os índices parciais localizam as publicações abertas ou lotadas do modo. A API verifica a sessão, o cargo e o motivo antes da alteração. Consulte o [guia de gestão do catálogo](gestao-catalogo.md).

### Ciclo de vida dos encontros

A migração `V17__schedule_encounter_lifecycle.sql` guarda `lifecycle_cycle` nas publicações e disponibilidades e agenda tarefas para os recursos preexistentes. Criação, renovação e reabertura gravam as tarefas na mesma transação do recurso. O ciclo avança com o prazo e a revisão pública também muda em outras operações, como uma edição ou um aceite.

A fila identifica cada tarefa por tipo de recurso, ID, ciclo e ação. Ao executar uma expiração, o PostgreSQL exige o mesmo ciclo e o vencimento alcançado. O lembrete revalida a conta, o ciclo e o prazo enquanto mantém a linha do recurso bloqueada. A caixa interna usa uma chave única por destinatário, recurso, tipo e ciclo. A remoção de jogo publica `PlayerGameRemoved` com a chave original do catálogo e encerra os recursos afetados na transação da remoção. Consulte as [regras de lembretes, renovação e expiração](proposta-pd-12-encontros.md#lembretes-renovação-e-expiração-no-backend).

### Aceites e preenchimento de vagas

Encontros publica `ConnectionAccepted` com a área e a posição ocupada na transação do aceite. Métricas grava a interação uma vez e identifica a primeira ocupação por ID da posição e número da vaga. A consulta restringe o acesso ao Dono e usa os índices por instante e área da V25. A migração recupera o histórico disponível antes da troca de versão. Na atualização, conclua a troca das instâncias que gravam aceites antes de retomar essas operações, para que todos os novos aceites publiquem os dados necessários. [Métricas de Encontros](metricas-de-encontros.md)

O cálculo de retorno agrupa os dois participantes de cada aceite pela primeira data no período. Os índices de participante e instante localizam o primeiro aceite posterior dentro da janela de 30 dias. O PostgreSQL devolve os totais de aceites, vagas e retorno na mesma consulta.
