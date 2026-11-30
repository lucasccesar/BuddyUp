# Amizades

O requisito RF-025, implementado na [#54](https://github.com/lucasccesar/BuddyUp/issues/54), vale nas quatro modalidades de Encontros. A amizade começa com um pedido entre duas contas ativas. Ela independe de publicação, vaga, candidatura ou convite. As regras de prazo e encerramento dos chats continuam ligadas às interações de Encontros.

`FriendshipService` aplica as seguintes regras.

- O pedido entra como `PENDING`. Um segundo pedido entre as mesmas contas, em qualquer direção, recebe `FRIENDSHIP_ALREADY_EXISTS` enquanto houver um pedido pendente ou vínculo aceito.
- Quem recebeu o pedido pode aceitá-lo ou recusá-lo. Quem enviou pode cancelá-lo enquanto estiver pendente. Após o aceite, os dois participantes veem o mesmo vínculo `ACCEPTED`.
- Qualquer participante pode remover o vínculo aceito. A API retorna `204` também ao repetir a remoção e não envia aviso.
- A lista inclui apenas os pedidos pendentes e as amizades aceitas da pessoa autenticada. A consulta por ID é restrita aos participantes.

Site e app podem usar as rotas `/v1/friendships` do [OpenAPI](../api/openapi.yaml). No site, comandos exigem sessão por cookie, origem confiável e CSRF. No app, exigem sessão nativa. As versões já instaladas continuam usando as mesmas rotas existentes.

O vínculo aceito permite identificar amigos para os avisos de novas atividades da [#55](https://github.com/lucasccesar/BuddyUp/issues/55). Chats seguem a regra da [#49](https://github.com/lucasccesar/BuddyUp/issues/49) e dependem de uma candidatura ou convite.
