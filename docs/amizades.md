# Amizades

O requisito RF-025, implementado na [#54](https://github.com/lucasccesar/BuddyUp/issues/54), vale nas quatro modalidades de Encontros. A amizade começa com um pedido entre duas contas ativas. Ela independe de publicação, vaga, candidatura ou convite. As regras de prazo e encerramento dos chats continuam ligadas às interações de Encontros.

`FriendshipService` aplica as seguintes regras.

- O pedido entra como `PENDING`. Um segundo pedido entre as mesmas contas, em qualquer direção, recebe `FRIENDSHIP_ALREADY_EXISTS` enquanto houver um pedido pendente ou vínculo aceito.
- Quem recebeu o pedido pode aceitá-lo ou recusá-lo. Quem enviou pode cancelá-lo enquanto estiver pendente. Após o aceite, os dois participantes veem o mesmo vínculo `ACCEPTED`.
- Qualquer participante pode remover o vínculo aceito. A API retorna `204` também ao repetir a remoção e não envia aviso.
- A lista inclui apenas os pedidos pendentes e as amizades aceitas da pessoa autenticada. A consulta por ID é restrita aos participantes.

Site e app podem usar as rotas `/v1/friendships` do [OpenAPI](../api/openapi.yaml). No site, comandos exigem sessão por cookie, origem confiável e CSRF. No app, exigem sessão nativa. As versões já instaladas continuam usando as mesmas rotas existentes.

## Bloqueio

`PUT /v1/blocks/{playerId}` aplica RF-026 nos quatro fluxos de Encontros. O pedido de amizade pendente é cancelado e a amizade aceita é removida na mesma transação. A descoberta e o detalhe de perfis, publicações e disponibilidades deixam de mostrar a outra pessoa nos dois sentidos. Novos pedidos de amizade, candidaturas e convites entre o par recebem 404.

Candidaturas pendentes ou aguardando reconfirmação e convites pendentes dentro do prazo passam a `CLOSED`. O servidor registra `PLAYER_BLOCKED` no banco e retorna `closeReason: null` nos detalhes e no histórico. O bloqueio preserva os aceites, as vagas ocupadas e as atividades abertas para terceiros. O chat deixa de aceitar escrita nos dois sentidos e conserva a janela de leitura já definida. A API mantém o histórico de interações acessível às pessoas participantes. Repetir o bloqueio conserva o instante original. [Issue #55](https://github.com/lucasccesar/BuddyUp/issues/55) · [Chat](chat.md)

## Atividades de amigos

RF-029 gera um aviso `FRIEND_ACTIVITY_OPENED` para cada amizade aceita ao criar uma publicação ou uma disponibilidade. Em uma criação com vários jogos, cada disponibilidade tem seu identificador e seu aviso. Edições, renovações e reaberturas preservam os avisos existentes. Antes de enviar pelo provedor, o backend consulta a mesma amizade e verifica se a atividade continua aberta. Remover a amizade ou bloquear a outra pessoa retira seus avisos de novas atividades da caixa e encerra as próximas tentativas. Um novo vínculo de amizade pode receber avisos das próximas atividades. [Notificações](notificacoes.md)
