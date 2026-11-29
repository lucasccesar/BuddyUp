# Proposta PD-12: contratos dos quatro fluxos de encontro

**Estado:** proposta para a [ESP-01 / #30](https://github.com/lucasccesar/BuddyUp/issues/30). As seções marcadas como **decisão pendente** não devem ser publicadas como regra definitiva no OpenAPI antes da aprovação no card. A API atual contém somente o aceite genérico planejado.

## Fontes e alcance

- A [descrição do produto](https://docs.google.com/document/d/1qPeuDknT7C6d4pYib4CnvLxECyaCefiD_KvuD8lncls/edit) descreve os quatro fluxos, a visibilidade, os prazos e a janela do chat.
- [ESP-03 / #32](https://github.com/lucasccesar/BuddyUp/issues/32) e [ESP-04 / #33](https://github.com/lucasccesar/BuddyUp/issues/33) detalham vagas pontuais, candidatura, aceite concorrente e reabertura.
- [ESP-05 / #34](https://github.com/lucasccesar/BuddyUp/issues/34), [ESP-06 / #35](https://github.com/lucasccesar/BuddyUp/issues/35) e [ESP-07 / #36](https://github.com/lucasccesar/BuddyUp/issues/36) detalham convites e recrutamento recorrente.
- [ESP-08 / #37](https://github.com/lucasccesar/BuddyUp/issues/37) define lembrete, renovação e efeitos de remoção de jogo ou desativação de modo. O [contrato HTTP](../api/openapi.yaml) já define os códigos `SLOT_UNAVAILABLE` e `INCOMPATIBLE_REQUIREMENTS` no aceite planejado.

O contrato cobre operações autenticadas. Perfis e publicações são visíveis apenas a pessoas conectadas. Comandos no navegador exigem sessão e prova CSRF; no aplicativo, sessão nativa. Listagem, filtros, busca, notificações e transporte do chat continuam nas issues próprias. O servidor aplica autorização e revalida o estado no instante de cada comando.

## Quatro recursos, sem confundir seus prazos

| Fluxo | Recurso principal | Criação e limite conhecido | Prazo e efeito do aceite |
| --- | --- | --- | --- |
| Grupo procurando alguém agora | Publicação `SPOT_GROUP` com posições por função ou quantidade | Jogo e modo ativos; no máximo uma publicação pontual ativa por pessoa e jogo | Aberta por 20 min; cada aceite ocupa exatamente uma posição. Lota quando não resta posição. |
| Pessoa disponível para completar grupo | Disponibilidade `SPOT_PLAYER`, com um item por jogo | Pode incluir vários jogos; convite pode ser direto, sem vaga | Item ativo por 20 min. Convite pendente dura 30 min, não reserva vaga e continua válido após o item expirar. Aceite encerra a disponibilidade e os demais convites pontuais pendentes. |
| Recrutador procurando alguém para jogar recorrentemente | Publicação `RECURRING_RECRUITMENT` com posições e requisitos | Representa o recrutador, não uma entidade de equipe; no máximo um anúncio recorrente ativo por pessoa e jogo | Dura 7 dias. Aceite ocupa uma posição e preserva candidaturas ainda elegíveis a outras posições. Reabertura é manual e inicia 7 dias novos. |
| Pessoa disponível para entrar em equipe | Disponibilidade `RECURRING_PLAYER`, com um item por jogo | Pode incluir vários jogos; convite exige publicação recorrente com vaga | Item ativo por 7 dias. Convite dura no máximo 3 dias. Aceite encerra apenas o item e os convites pendentes daquele jogo. |

Uma publicação usa `modeId` ativo e posições vinculadas ao modo. Para modos com funções, cada posição aponta para `roleId`; sem funções, a posição representa quantidade. O convite pontual sem publicação pode usar apenas `gameId`; o convite recorrente exige publicação e posição. `expiresAt` e todos os instantes são UTC ISO 8601. O cliente exibe o horário local sem alterar a regra do servidor.

### Dependência do catálogo e do perfil

| Momento | Verificação proposta | Resultado |
| --- | --- | --- |
| Publicar/editar | Jogo e modo ativos; função, plataforma, servidor e tamanho vinculados ao modo | Referência inexistente ou desativada rejeitada; incompatibilidade explícita bloqueia. |
| Candidatar ou convidar | Pessoa, jogo, posição e requisitos informados; bloqueios entre pessoas verificados no servidor | Sem opção compatível, `422 INCOMPATIBLE_REQUIREMENTS`; dado não verificável aparece como aviso. |
| Aceitar | Reconsultar catálogo, perfil, posição livre, bloqueios, prazo e estado de ambas as partes na mesma transação | Um aceite concorrente recebe `409 SLOT_UNAVAILABLE`; incompatibilidade comprovada recebe `422`. |
| Desativar modo ou remover jogo do perfil | Não aceitar novos comandos para a referência desativada; publicar evento para encerramento dos recursos afetados | O encerramento das publicações e interações será implementado em [ESP-08 / #37](https://github.com/lucasccesar/BuddyUp/issues/37) e na integração com [CAT-03 / #23](https://github.com/lucasccesar/BuddyUp/issues/23). |

O cadastro dos dados de jogo da pessoa pertence à [PERF-01 / #26](https://github.com/lucasccesar/BuddyUp/issues/26). A API de elegibilidade da #22 retorna `UNVERIFIED` com `canProceed: true` para rank ausente e regras textuais que não consegue conferir. A proposta mantém esse comportamento ao criar e aceitar interações; uma incompatibilidade comprovada continua bloqueando.

## Modelo de estado proposto

| Recurso | Estados públicos | Transições e motivos relevantes |
| --- | --- | --- |
| Publicação | `OPEN`, `FULL`, `CLOSED`, `EXPIRED` | Criar → `OPEN`; último aceite → `FULL`; encerramento explícito, jogo removido, modo desativado ou conta encerrada → `CLOSED` com `closeReason`; vencimento → `EXPIRED`. Saída elegível pode reabrir `FULL` para `OPEN`. |
| Item de disponibilidade | `ACTIVE`, `CLOSED`, `EXPIRED` | Criar/renovar → `ACTIVE`; cancelamento, aceite ou remoção do jogo → `CLOSED` com motivo; vencimento → `EXPIRED`. A disponibilidade expirada não invalida convite independente ainda vigente. |
| Candidatura ou convite | `PENDING`, `ACCEPTED`, `DECLINED`, `CANCELLED`, `CLOSED`, `EXPIRED`, `RECONFIRMATION_REQUIRED` | Candidatura lotada ou incompatível fecha com motivo. Se a publicação pontual reabrir, candidaturas elegíveis fechadas por lotação passam para reconfirmação, nunca voltam automaticamente a `PENDING`. |

`status` descreve a ação ainda possível; `closeReason` explica um encerramento. O histórico mantém `acceptedAt`, `closedAt` e `expiresAt` quando relevantes. A resposta deve incluir um `revision` monotônico para o cliente detectar uma visão antiga; a transação do servidor continua sendo a garantia contra dois aceites da última posição. Um convite pendente nunca diminui `openSlots`.

### Janela da conversa vinculada

| Interação | Envio e encerramento conhecidos |
| --- | --- |
| Candidatura pontual | Conversa privada por candidatura; pedido encerrado fecha a conversa. Se aceito, continua aberta por 30 min após o aceite. |
| Candidatura recorrente | Conversa privada por candidatura; fecha 30 min após o aceite ou a recusa. |
| Convite direto pontual | Conversa dura 30 min desde o envio do convite. |

Uma conversa encerrada continua visível por 30 min, mas não aceita novas mensagens. O transporte em tempo real e a retenção são definidos em [CHAT-01 / #48](https://github.com/lucasccesar/BuddyUp/issues/48) e [CHAT-02 / #49](https://github.com/lucasccesar/BuddyUp/issues/49); a #30 fornece somente os estados e os prazos para esses contratos.

## Operações HTTP propostas

Os nomes abaixo são candidatos para o OpenAPI da #30. Os detalhes de campos, exemplos e erros serão versionados depois de fechar as decisões pendentes.

| Operação | Finalidade |
| --- | --- |
| `POST /v1/publications` | Criar `SPOT_GROUP` ou `RECURRING_RECRUITMENT`; resposta `201` com `Location` e `expiresAt`. |
| `GET /v1/publications/{id}` | Ler estado, posições, ocupação e prazos atualizados. |
| `PATCH /v1/publications/{id}` | Editar posições/requisitos; preservar candidaturas que ainda têm opção compatível. |
| `POST /v1/publications/{id}/close` | Encerrar explicitamente pelo autor. |
| `POST /v1/publications/{id}/renew` | Renovar anúncio recorrente sem perder o tempo restante. |
| `POST /v1/publications/{id}/reopen` | Reabrir manualmente recrutamento recorrente; reabertura pontual por saída elegível ocorre no comando de saída. |
| `POST /v1/publications/{id}/applications` | Candidatar-se às posições compatíveis; cria interação e conversa privada. |
| `POST /v1/availabilities` | Ativar itens de disponibilidade por jogo para um dos dois fluxos. |
| `POST /v1/availabilities/{id}/renew` e `DELETE /v1/availabilities/{id}` | Renovar ou cancelar itens ativos. |
| `POST /v1/invitations` | Convidar pessoa disponível, com ou sem vaga conforme o fluxo. |
| `POST /v1/interactions/{id}/accept`, `/decline`, `/cancel`, `/leave`, `/reconfirm` | Decidir, cancelar antes do aceite, sair depois do aceite ou reconfirmar conforme ator e estado. O aceite existente no OpenAPI será ampliado, sem renomear a rota. |

Comandos inválidos retornam `application/problem+json`. Proposta de códigos estáveis: `PUBLICATION_NOT_FOUND`, `AVAILABILITY_NOT_FOUND`, `INTERACTION_NOT_FOUND` (`404` para recurso inexistente ou invisível); `ACTION_FORBIDDEN` (`403`); `PUBLICATION_LIMIT_REACHED`, `INTERACTION_EXPIRED`, `SLOT_UNAVAILABLE`, `STATE_CONFLICT` (`409`); `INCOMPATIBLE_REQUIREMENTS` (`422`). Uma incompatibilidade comprovada bloqueia o aceite. Dados que o catálogo não consegue verificar geram aviso conforme a [decisão da #22](catalogo-elegibilidade.md), sem afirmar compatibilidade definitiva.

### Exemplos de payload para revisão

Criação de uma publicação pontual com uma posição por função:

```http
POST /v1/publications
Content-Type: application/json

{"kind":"SPOT_GROUP","gameId":"11111111-1111-4111-8111-111111111111","modeId":"22222222-2222-4222-8222-222222222222","positions":[{"roleId":"33333333-3333-4333-8333-333333333333","count":1}]}
```

```http
HTTP/1.1 201 Created
Location: /v1/publications/44444444-4444-4444-8444-444444444444
Content-Type: application/json

{"id":"44444444-4444-4444-8444-444444444444","kind":"SPOT_GROUP","status":"OPEN","gameId":"11111111-1111-4111-8111-111111111111","modeId":"22222222-2222-4222-8222-222222222222","positions":[{"id":"55555555-5555-4555-8555-555555555555","roleId":"33333333-3333-4333-8333-333333333333","total":1,"open":1}],"revision":1,"expiresAt":"2026-11-29T20:20:00Z"}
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

## Decisões pendentes para aprovação

1. **Saída depois da lotação:** por quanto tempo uma pessoa aceita pode sair ou ser removida de forma a reabrir automaticamente uma publicação pontual `FULL`? Proposta: permitir enquanto a janela da conversa daquele aceite estiver aberta (30 min). Depois, a publicação permanece encerrada e o autor cria outra.
2. **Mudança da pessoa candidata:** se plataforma, rank ou função informada mudar depois da candidatura, a proposta é revalidar no aceite. Se houver incompatibilidade comprovada, retornar `422` e fechar a candidatura com `REQUIREMENTS_CHANGED`; informação não verificável mantém aviso. A edição da publicação continua fechando imediatamente apenas pedidos sem opção compatível, como exige a #32.
3. **Convite recorrente após o status vencer:** a #36 fixa até 3 dias para o convite, mas não diz se o fim da disponibilidade de 7 dias o cancela. Proposta: manter o convite válido até seu próprio prazo, como no convite pontual; ao aceitar, encerrar apenas o jogo associado.

Após aprovar essas três escolhas, atualizar o OpenAPI com esquemas por tipo, exemplos de respostas e testes de contrato/mocks; registrar as decisões no card da #30. A issue só se conclui com contrato versionado **e** exemplos aprovados.
