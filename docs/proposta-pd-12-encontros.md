# Proposta PD-12: contratos dos quatro fluxos de encontro

**Estado:** decisões de comportamento e exemplos de contrato aprovados na [ESP-01 / #30](https://github.com/lucasccesar/BuddyUp/issues/30). O backend cobre publicação, candidatura, disponibilidade e convites dos dois fluxos, além de saída, remoção e reconfirmação pontuais. [ESP-03 / #32](https://github.com/lucasccesar/BuddyUp/issues/32), [ESP-04 / #33](https://github.com/lucasccesar/BuddyUp/issues/33), [ESP-05 / #34](https://github.com/lucasccesar/BuddyUp/issues/34), [ESP-06 / #35](https://github.com/lucasccesar/BuddyUp/issues/35) e [ESP-07 / #36](https://github.com/lucasccesar/BuddyUp/issues/36).

## Fontes e alcance

- A [descrição do produto](https://docs.google.com/document/d/1qPeuDknT7C6d4pYib4CnvLxECyaCefiD_KvuD8lncls/edit) descreve os quatro fluxos, a visibilidade, os prazos e a janela do chat.
- [ESP-03 / #32](https://github.com/lucasccesar/BuddyUp/issues/32) e [ESP-04 / #33](https://github.com/lucasccesar/BuddyUp/issues/33) detalham vagas pontuais, candidatura, aceite concorrente e reabertura.
- [ESP-05 / #34](https://github.com/lucasccesar/BuddyUp/issues/34), [ESP-06 / #35](https://github.com/lucasccesar/BuddyUp/issues/35) e [ESP-07 / #36](https://github.com/lucasccesar/BuddyUp/issues/36) detalham convites e recrutamento recorrente.
- [ESP-08 / #37](https://github.com/lucasccesar/BuddyUp/issues/37) define lembrete, renovação e efeitos de remoção de jogo ou desativação de modo. O [contrato HTTP](../api/openapi.yaml) define os códigos `SLOT_UNAVAILABLE` e `INCOMPATIBLE_REQUIREMENTS` para o aceite.

O contrato cobre operações autenticadas. Perfis e publicações são visíveis apenas a pessoas conectadas. Comandos no navegador exigem sessão e prova CSRF; no aplicativo, sessão nativa. Listagem, filtros, busca, notificações e transporte do chat continuam nas issues próprias. O servidor aplica autorização e revalida o estado no instante de cada comando.

## Quatro recursos, sem confundir seus prazos

| Fluxo | Recurso principal | Criação e limite conhecido | Prazo e efeito do aceite |
| --- | --- | --- | --- |
| Grupo procurando alguém agora | Publicação `SPOT_GROUP` com posições por função ou quantidade | Jogo e modo ativos; no máximo uma publicação pontual ativa por pessoa e jogo | Aberta por 20 min; cada aceite ocupa exatamente uma posição. Lota quando não resta posição. |
| Pessoa disponível para completar grupo | Disponibilidade `SPOT_PLAYER`, com um item por jogo | Pode incluir vários jogos; convite pode ser direto, sem vaga | Item ativo por 20 min. Convite pendente dura 30 min, não reserva vaga e continua válido após o item expirar. Aceite encerra a disponibilidade e os demais convites pontuais pendentes. |
| Recrutador procurando alguém para jogar recorrentemente | Publicação `RECURRING_RECRUITMENT` com posições e requisitos | Representa o recrutador, não uma entidade de equipe; no máximo um anúncio recorrente ativo por pessoa e jogo | Dura 7 dias. Aceite ocupa uma posição e preserva candidaturas ainda elegíveis a outras posições. Reabertura é manual e inicia 7 dias novos. |
| Pessoa disponível para entrar em equipe | Disponibilidade `RECURRING_PLAYER`, com um item por jogo | Pode incluir vários jogos; convite exige publicação recorrente com vaga | Item ativo por 7 dias. Convite dura no máximo 3 dias. Aceite encerra apenas o item e os convites pendentes daquele jogo. |

Uma publicação usa `modeId` ativo e posições vinculadas ao modo. Para modos com funções, cada posição aponta para `roleId`; sem funções, a posição representa quantidade. O convite pontual sem publicação pode usar apenas `gameId`; o convite recorrente exige publicação e posição. `expiresAt` e todos os instantes são UTC ISO 8601. O cliente exibe o horário local sem alterar a regra do servidor.

### Disponibilidade e convites pontuais no backend

`AvailabilityService` abre os itens para jogos ativos em uma única transação. Um mesmo jogo pode ter um item ativo por jogador. A consulta própria inclui os estados finais dos últimos sete dias. Cancelar manualmente um item encerra os convites pendentes vinculados a ele. A API calcula o vencimento no instante da consulta ou do comando.

`InvitationService` exige que o prazo da disponibilidade esteja vigente ao criar o convite. O convite direto verifica o jogo e o convite com vaga verifica a publicação do remetente e sua posição. O destinatário pode aceitar ou recusar, e o remetente pode cancelar. O aceite encerra os itens de disponibilidade ainda ativos e os outros convites pontuais pendentes do destinatário, inclusive de outros jogos. Um convite com vaga também ocupa a posição na mesma transação. Encerrar a publicação fecha os convites vinculados e preserva os diretos.

Site e app podem usar os tipos `SPOT_PLAYER` e `SPOT_INVITATION` nas rotas indicadas como disponíveis no [OpenAPI](../api/openapi.yaml). Comandos do site usam cookie e CSRF, e comandos do app usam sessão nativa. O chat do convite depende da entrega da #49.

### Dependência do catálogo e do perfil

| Momento | Verificação proposta | Resultado |
| --- | --- | --- |
| Publicar/editar | Jogo e modo ativos; função, plataforma, servidor e tamanho vinculados ao modo | Referência inexistente ou desativada rejeitada; incompatibilidade explícita bloqueia. |
| Candidatar ou convidar | Pessoa, jogo, posição e requisitos informados; bloqueios entre pessoas verificados no servidor | Sem opção compatível, `422 INCOMPATIBLE_REQUIREMENTS`; dado não verificável aparece como aviso. |
| Aceitar | Reconsultar catálogo, perfil, posição livre, bloqueios, prazo e estado de ambas as partes na mesma transação | Um aceite concorrente recebe `409 SLOT_UNAVAILABLE`; incompatibilidade comprovada recebe `422`. |
| Desativar modo ou remover jogo do perfil | Publicar evento para encerramento dos recursos afetados | A [#23](https://github.com/lucasccesar/BuddyUp/issues/23) integra a desativação do modo. A [#37](https://github.com/lucasccesar/BuddyUp/issues/37) integra a remoção do jogo do perfil. |

O cadastro dos dados de jogo da pessoa pertence à [PERF-01 / #26](https://github.com/lucasccesar/BuddyUp/issues/26). A API de elegibilidade da #22 retorna `UNVERIFIED` com `canProceed: true` para rank ausente e regras textuais que não consegue conferir. A proposta mantém esse comportamento ao criar e aceitar interações; uma incompatibilidade comprovada continua bloqueando.

Em requisitos que oferecem várias plataformas, ranks ou servidores, uma opção compatível satisfaz a respectiva lista. As categorias informadas devem ser satisfeitas em conjunto. Uma lista ausente não restringe a candidatura.

## Modelo de estado proposto

| Recurso | Estados públicos | Transições e motivos relevantes |
| --- | --- | --- |
| Publicação | `OPEN`, `FULL`, `CLOSED`, `EXPIRED` | Criar → `OPEN`; último aceite → `FULL`; encerramento explícito, jogo removido, modo desativado ou conta encerrada → `CLOSED` com `closeReason`; vencimento → `EXPIRED`. Saída elegível pode reabrir `FULL` para `OPEN`. |
| Item de disponibilidade | `ACTIVE`, `CLOSED`, `EXPIRED` | Criar/renovar → `ACTIVE`; cancelamento, aceite ou remoção do jogo → `CLOSED` com motivo; vencimento → `EXPIRED`. A disponibilidade expirada não invalida convite independente ainda vigente; cancelamento manual encerra convites pendentes vinculados. |
| Candidatura ou convite | `PENDING`, `ACCEPTED`, `DECLINED`, `CANCELLED`, `CLOSED`, `EXPIRED`, `RECONFIRMATION_REQUIRED` | Candidatura lotada ou incompatível fecha com motivo. Se a publicação pontual reabrir, candidaturas elegíveis fechadas por lotação passam para reconfirmação, nunca voltam automaticamente a `PENDING`. |

`status` descreve a ação ainda possível; `closeReason` explica um encerramento. A interação expõe `acceptedAt`, `closedAt` e `expiresAt` quando relevantes. Publicações e disponibilidades incluem `revision` monotônico para o cliente detectar uma visão antiga; a transação do servidor continua sendo a garantia contra dois aceites da última posição. Um convite pendente nunca diminui `openSlots`.

### Janela da conversa vinculada

| Interação | Envio e encerramento conhecidos |
| --- | --- |
| Candidatura pontual | Conversa privada por candidatura; pedido encerrado fecha a conversa. Se aceito, continua aberta por 30 min após o aceite. |
| Candidatura recorrente | Conversa privada por candidatura; fecha 30 min após o aceite ou a recusa. |
| Convite direto pontual | Conversa dura 30 min desde o envio do convite. |

Uma conversa encerrada continua visível por 30 min, mas não aceita novas mensagens. O transporte em tempo real e a retenção são definidos em [CHAT-01 / #48](https://github.com/lucasccesar/BuddyUp/issues/48) e [CHAT-02 / #49](https://github.com/lucasccesar/BuddyUp/issues/49); a #30 fornece somente os estados e os prazos para esses contratos.

## Operações HTTP propostas

Estas operações e seus campos estão no OpenAPI. A implementação ocorre nas issues de cada fluxo.

| Operação | Finalidade |
| --- | --- |
| `POST /v1/publications` | Criar `SPOT_GROUP` ou `RECURRING_RECRUITMENT`; resposta `201` com `Location` e `expiresAt`. |
| `GET /v1/publications/{id}` | Ler estado, posições, ocupação e prazos atualizados. |
| `GET /v1/matchmaking/home` | Consultar as contagens dos quatro fluxos para cada jogo ativo do próprio perfil. |
| `GET /v1/matchmaking/discovery` | Buscar publicações e disponibilidades vigentes em um fluxo, com filtros por jogo e idioma. |
| `GET /v1/matchmaking/activities` | Consultar publicações, disponibilidades e interações da própria pessoa. |
| `PATCH /v1/publications/{id}` | Editar posições/requisitos; preservar candidaturas que ainda têm opção compatível. |
| `POST /v1/publications/{id}/close` | Encerrar explicitamente pelo autor. |
| `POST /v1/publications/{id}/renew` | Renovar anúncio recorrente sem perder o tempo restante. |
| `POST /v1/publications/{id}/reopen` | Reabrir manualmente recrutamento recorrente; reabertura pontual por saída elegível ocorre no comando de saída. |
| `POST /v1/publications/{id}/applications` | Candidatar-se às posições compatíveis; cria interação e conversa privada. |
| `POST /v1/availabilities` | Ativar itens de disponibilidade por jogo para um dos dois fluxos. |
| `GET /v1/availabilities` e `GET /v1/availabilities/{id}` | Consultar os próprios itens e seus prazos, ou o item visível na descoberta. |
| `POST /v1/availabilities/{id}/renew` e `DELETE /v1/availabilities/{id}` | Renovar ou cancelar itens ativos. |
| `POST /v1/invitations` | Convidar pessoa disponível, com ou sem vaga conforme o fluxo. |
| `POST /v1/interactions/{id}/accept`, `/decline`, `/cancel`, `/leave`, `/remove`, `/reconfirm` | Decidir, cancelar antes do aceite, sair ou remover depois do aceite, ou reconfirmar conforme ator e estado. |

`/leave` e `/remove` retornam a interação e a publicação atualizada na mesma resposta; para convite direto sem publicação, o segundo campo é nulo. Assim o cliente sabe se a saída reabriu uma posição e qual é o novo `expiresAt`.

### Publicação pontual no backend

A #32 aplica RF-010 e RF-012 em `PublicationService` e `PublicationRules`. O autor conta para a capacidade de equipe configurada no modo. O máximo por função também vem do catálogo. Os tamanhos aceitos para entrar na fila do jogo são independentes da capacidade durante a formação do grupo.

Na edição, `revision` deve corresponder à versão atual. O servidor preserva os identificadores das posições que mantiveram função e requisitos. Para as demais posições, reaproveita identificadores da mesma função na ordem anterior quando possível. As candidaturas mantêm suas opções escolhidas e são encerradas quando nenhuma dessas opções continua livre e compatível. Se o perfil não informa rank, a candidatura pode permanecer pendente. O encerramento manual fecha as candidaturas pendentes e registra o instante de encerramento da interação.

O site e o app usam os mesmos campos, estados e códigos previstos para o fluxo pontual. A sessão web exige CSRF para mudanças. O app usa o token de sessão nativo.

### Candidaturas e reabertura pontual no backend

A #33 aplica RF-013 e RF-014 em `ApplicationService` e `SpotDepartureService`. Uma pessoa pode se candidatar a uma ou mais posições de uma vaga pontual. No aceite, o servidor escolhe a primeira opção livre e compatível na ordem do anúncio. A ocupação e o aceite são gravados juntos. Quem perder a disputa pela última posição recebe `409 SLOT_UNAVAILABLE` com o estado atual da publicação.

A saída de quem foi aceito ou a remoção pelo autor libera a posição. Se a vaga ainda estiver aberta, o prazo continua o mesmo. Uma vaga lotada pode reabrir por 20 minutos se a saída ocorrer até 30 minutos após aquele aceite e o autor ainda puder manter o anúncio aberto naquele jogo. Quando já há outra vaga aberta no jogo, a vaga anterior fica expirada após a saída. A API devolve zero posições abertas para publicações expiradas.

Pedidos fechados por lotação passam a `RECONFIRMATION_REQUIRED` quando voltam a ter pelo menos uma opção compatível. A pessoa candidata tem até o novo vencimento para reconfirmar e voltar a `PENDING`. O servidor registra avisos de remoção e reconfirmação na mesma transação da mudança. A consulta à caixa de avisos e os canais de entrega pertencem à #46. O chat permanece no escopo da #49.

O site e o app podem enviar candidaturas pontuais pela rota de candidaturas já publicada no [OpenAPI](../api/openapi.yaml). As versões instaladas podem continuar usando as mesmas rotas e campos de convites e do recrutamento recorrente. Para exibir a reconfirmação pontual, o cliente trata `RECONFIRMATION_REQUIRED` e chama `/reconfirm`.

### Recrutamento recorrente no backend

A #35 aplica RF-017 em `PublicationService` e `ApplicationService`. Cada autor pode ter um recrutamento aberto de sete dias por jogo. A capacidade e os limites por função do catálogo se aplicam às posições anunciadas. O anúncio e as posições podem ser editados enquanto estiverem abertos, preservando as ocupações existentes.

A candidatura pode apontar para várias posições do anúncio, com pelo menos uma livre e compatível. No aceite, o servidor revalida catálogo e perfil e usa a primeira posição livre e compatível na ordem do anúncio. Candidaturas afetadas que ainda têm outra posição livre e compatível continuam pendentes. Se o perfil mudou e perdeu a compatibilidade, a API encerra a candidatura com `REQUIREMENTS_CHANGED` e responde `422`. Informação ausente que permite continuar aparece em `warnings` na resposta do aceite.

O autor pode reabrir um anúncio vencido ou encerrado por ele que ainda tenha vaga. O novo prazo é de sete dias a partir da reabertura. Posições ocupadas mantêm o vínculo com quem foi aceito e as candidaturas do período anterior guardam o estado final. A implementação da conversa vinculada pertence à #49.

O site e o app usam os mesmos campos nos dois tipos de anúncio. Os avisos do aceite são opcionais, e os clientes existentes podem continuar usando `id` e `status`. Consulte o [OpenAPI](../api/openapi.yaml).

### Disponibilidade e convites para equipes no backend

A #36 aplica RF-018 em `AvailabilityService` e `InvitationService`. A disponibilidade para entrar em equipe dura sete dias por jogo. Para convidar, o autor precisa ter um anúncio de recrutamento aberto com uma posição livre e compatível no jogo escolhido. O convite vence no primeiro dos dois prazos, três dias após o envio ou no vencimento da publicação. Se a disponibilidade vencer antes, o convite já enviado continua válido enquanto estiver dentro desse prazo.

O aceite ocupa a posição, encerra a busca recorrente ativa e fecha os demais convites recorrentes pendentes daquele jogo na mesma transação. O filtro inclui convites feitos em ciclos anteriores de disponibilidade. Outros jogos e a busca para jogar agora seguem ativos conforme seus próprios prazos. Quando a posição fica lotada, candidaturas com outra posição compatível continuam pendentes.

O site e o app podem usar `RECURRING_PLAYER` e `RECURRING_INVITATION` nas operações existentes. As versões instaladas continuam usando os campos já contratados para os convites pontuais. A implementação do chat pertence à #49. Consulte o [OpenAPI](../api/openapi.yaml).

### Lembretes, renovação e expiração no backend

A #37 aplica RF-008 e RF-019. `EncounterLifecycle` agenda um lembrete por ciclo, cinco minutos antes do vencimento nos fluxos pontuais e 24 horas antes nos recorrentes. No horário, o servidor registra um aviso interno se o recurso e a conta ainda estiverem ativos. A caixa de avisos e sua entrega pertencem à #46.

O próprio jogador pode renovar uma disponibilidade ativa, somando 20 minutos ou sete dias ao vencimento atual. O autor de um anúncio recorrente aberto pode somar sete dias ao vencimento atual. Candidaturas pendentes com aquele mesmo vencimento acompanham o anúncio. Cada convite expira no prazo que recebeu ao ser enviado. A renovação e a reabertura iniciam um novo ciclo.

Ao vencer, uma publicação aberta ou uma disponibilidade ativa passa a `EXPIRED`. Candidaturas pendentes expiram junto da publicação. Um convite vinculado cuja publicação vence primeiro recebe `PUBLICATION_CLOSED` no instante do vencimento dela. O vencimento da disponibilidade permite aceitar convites ainda válidos.

Remover um jogo do perfil encerra as publicações abertas ou lotadas, as disponibilidades ativas e os pedidos pendentes da pessoa naquele jogo com `GAME_REMOVED`. Também encerra pedidos pendentes vinculados às publicações dela. Os aceites continuam no histórico. O site e o app podem chamar as rotas de renovação do [OpenAPI](../api/openapi.yaml) com os mesmos formatos de autenticação usados nos demais comandos.

### Home, descoberta e atividades no backend

A #38 aplica RF-009 e RF-024 em `MatchmakingQueryService`. A Home retorna quatro contagens por jogo ativo do próprio perfil, incluindo jogos sem resultados. A descoberta lista itens vigentes de outras pessoas. Quando há filtro de idioma, basta o perfil corresponder a um dos idiomas informados. A busca e a Home excluem contas inativas e bloqueios nos dois sentidos, e o detalhe por ID devolve `404` para os mesmos casos de conta ou bloqueio. A emissão de bloqueios e seus efeitos sobre amizades, interações e avisos pertencem à #55.

Minhas atividades reúne publicações e disponibilidades próprias, candidaturas enviadas ou recebidas e convites dos quais a pessoa participa. Atividades finalizadas saem da listagem quando completam sete dias, com a data de aceite, encerramento ou vencimento conforme o estado. Publicações lotadas contam a partir do preenchimento. A busca e o histórico oferecem cursor com desempate e limite de 1 a 100. As três consultas exigem sessão e usam os mesmos formatos no site e no app. Consulte o [OpenAPI](../api/openapi.yaml).

Comandos inválidos retornam `application/problem+json`. Proposta de códigos estáveis: `PUBLICATION_NOT_FOUND`, `AVAILABILITY_NOT_FOUND`, `INTERACTION_NOT_FOUND` (`404` para recurso inexistente ou invisível); `ACTION_FORBIDDEN` (`403`); `PUBLICATION_LIMIT_REACHED`, `INTERACTION_EXPIRED`, `SLOT_UNAVAILABLE`, `STATE_CONFLICT` (`409`); `INCOMPATIBLE_REQUIREMENTS` (`422`). Uma incompatibilidade comprovada bloqueia o aceite. Dados que o catálogo não consegue verificar geram aviso conforme a [decisão da #22](catalogo-elegibilidade.md), sem afirmar compatibilidade definitiva.

### Exemplos de payload para revisão

Criação de uma publicação pontual com uma posição por função:

```http
POST /v1/publications
Content-Type: application/json

{"kind":"SPOT_GROUP","gameId":"11111111-1111-4111-8111-111111111111","modeId":"22222222-2222-4222-8222-222222222222","positions":[{"roleId":"33333333-3333-4333-8333-333333333333","quantity":1}]}
```

```http
HTTP/1.1 201 Created
Location: /v1/publications/44444444-4444-4444-8444-444444444444
Content-Type: application/json

{"id":"44444444-4444-4444-8444-444444444444","kind":"SPOT_GROUP","ownerId":"77777777-7777-4777-8777-777777777777","status":"OPEN","closeReason":null,"gameId":"11111111-1111-4111-8111-111111111111","modeId":"22222222-2222-4222-8222-222222222222","positions":[{"id":"55555555-5555-4555-8555-555555555555","roleId":"33333333-3333-4333-8333-333333333333","quantity":1,"open":1,"requirements":{}}],"revision":1,"createdAt":"2026-11-29T20:00:00Z","expiresAt":"2026-11-29T20:20:00Z"}
```

Aceite concorrente depois de outra pessoa ocupar a última posição:

```http
HTTP/1.1 409 Conflict
Content-Type: application/problem+json

{"type":"about:blank","title":"Conflict","status":409,"code":"SLOT_UNAVAILABLE","current":{"publicationId":"44444444-4444-4444-8444-444444444444","status":"FULL","revision":2,"openSlots":0}}
```

Convite pontual direto, sem vaga vinculada, para uma pessoa disponível naquele jogo:

```http
POST /v1/invitations
Content-Type: application/json

{"kind":"SPOT","availabilityId":"66666666-6666-4666-8666-666666666666","gameId":"11111111-1111-4111-8111-111111111111"}
```

Os UUIDs e horários acima são fictícios. Esses exemplos definem a forma proposta, não afirmam que as rotas já estejam implementadas. O estado atualizado no `409` evita que o cliente trate uma vaga lotada como ainda disponível; o servidor continua decidindo o aceite na transação.

## Exemplos para testes e mock

1. **Última vaga:** publicação `OPEN`, uma posição livre e duas candidaturas `PENDING`. Dois aceites simultâneos disputam a mesma posição; apenas um termina `ACCEPTED`. O outro recebe `409 SLOT_UNAVAILABLE` com o estado atualizado; a publicação fica `FULL`.
2. **Prazo exato:** a ação é válida somente quando `now < expiresAt`. Em `now == expiresAt`, o servidor retorna `409 INTERACTION_EXPIRED` ou `STATE_CONFLICT` para o recurso, e a representação mostra `EXPIRED`. O relógio do cliente não decide o resultado.
3. **Edição de posições:** a candidatura que ainda corresponde a alguma posição permanece pendente; a que perdeu todas as opções fecha com `closeReason: REQUIREMENTS_CHANGED`. Conversas seguem a janela do fluxo.
4. **Reabertura pontual:** a saída elegível de um participante aceito numa publicação `FULL` cria um novo prazo de 20 min. Candidaturas fechadas por lotação recebem `RECONFIRMATION_REQUIRED` apenas se forem novamente elegíveis; não competem pela vaga antes da reconfirmação.
   Se a publicação ainda está `OPEN`, a saída devolve a posição sem mudar o vencimento original.
5. **Convite pontual:** o item de disponibilidade expira aos 20 min, mas um convite enviado antes disso pode ser aceito até seu próprio prazo de 30 min. Se houver vaga vinculada, o aceite revalida e ocupa uma posição; convite pendente não a reserva.
6. **Recrutamento recorrente:** aceite ocupa uma posição e deixa pendentes as candidaturas compatíveis com outras posições. A reabertura manual inicia prazo novo de 7 dias. Convite para pessoa disponível exige vaga publicada e dura no máximo 3 dias.
7. **Catálogo:** plataforma explicitamente indisponível ou modo desativado impede publicação ou aceite. Rank ausente e regra textual não verificável geram aviso; o servidor revalida no aceite para não confiar em dados antigos.
8. **Renovação antecipada:** para um item pontual que venceria às 18:00, uma confirmação às 17:55 propõe novo vencimento às 18:20, preservando os 5 min restantes e somando 20 min. No fluxo recorrente, soma 7 dias ao vencimento anterior. Jobs de expiração do ciclo antigo não encerram o recurso renovado.
9. **Cancelamento manual:** ao cancelar disponibilidade ativa, ela fica `CLOSED` com `PLAYER_CANCELLED`; convites pendentes vinculados ficam `CLOSED` com `AVAILABILITY_CANCELLED`. Se o item apenas vencer, convites já enviados preservam seu próprio prazo.
10. **Alternativas de requisito:** uma vaga com plataformas PC ou console e ranks Ouro ou Platina admite uma opção de cada lista; uma plataforma compatível sem rank compatível não satisfaz a vaga. Dado sem verificação recebe aviso conforme a #22.

## Decisões PD-12 confirmadas

1. **Saída depois da lotação:** uma saída ou remoção de pessoa aceita pode reabrir automaticamente a publicação pontual `FULL` até 30 min após aquele aceite. Depois disso, a publicação não reabre por essa saída; o autor pode criar outra.
2. **Mudança da pessoa candidata:** plataforma, rank e função são revalidados no aceite. Uma incompatibilidade comprovada retorna `422 INCOMPATIBLE_REQUIREMENTS` e encerra a candidatura com `closeReason: REQUIREMENTS_CHANGED`; informação não verificável mantém aviso. A edição da publicação fecha imediatamente apenas pedidos sem opção compatível, como exige a #32.
3. **Convite recorrente após o status vencer:** convite já enviado permanece válido até seu próprio prazo, de até 3 dias, mesmo se o item de disponibilidade expirar antes. O aceite encerra apenas o jogo associado.
4. **Cancelamento manual da disponibilidade:** convites pendentes vinculados ao item são encerrados; o vencimento automático, sem ação da pessoa, não os encerra.
5. **Alternativas de requisitos:** uma opção compatível de cada lista informada é suficiente; todas as categorias informadas precisam ser satisfeitas.

As cinco escolhas foram confirmadas pelo usuário em 29/11/2026. O OpenAPI inclui esquemas por tipo, exemplos de respostas e testes de contrato/mocks. A issue só se conclui com contrato versionado **e** exemplos aprovados no card.
