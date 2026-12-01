# Elogios por conexão

A #58 aplica RF-027 a candidaturas e convites aceitos nos quatro fluxos de Encontros. Cada participante pode elogiar a outra pessoa uma vez por interação, escolhendo uma ou mais categorias ativas daquele jogo. O prazo começa no aceite e termina ao completar sete dias. A desistência ou remoção registrada bloqueia os novos envios. Contagens de elogios já enviados continuam no perfil.

O lembrete é agendado para 24 horas após o aceite. Quando a fila executa a tarefa, o servidor confere a conexão, as contas, o prazo, as categorias e os envios já feitos. Cada pessoa elegível pode receber um aviso interno por interação. A consulta da caixa de avisos e os canais de entrega pertencem à #46.

## API

1. Consulte `GET /v1/interactions/{interactionId}/compliments` para obter as categorias, o prazo e o estado do envio da pessoa autenticada.
2. Envie as categorias em `POST /v1/interactions/{interactionId}/compliments`. O servidor identifica o destinatário pela interação.
3. Consulte `GET /v1/profiles/{playerId}/compliments` para obter os totais por jogo e categoria. A resposta contém apenas essas três informações.

As três rotas usam os mesmos formatos no site e no app. O envio pelo site exige a proteção contra requisições forjadas usada nos demais comandos com sessão web. A interface pertence à #59. Consulte o [OpenAPI](../api/openapi.yaml).

## Categorias por jogo

O catálogo provisiona em `buddyup.compliment_category` os códigos aprovados de cada jogo. Use a origem e o ID interno da linha em `buddyup.catalog_games`. A chave é `(source_catalog, game_id, code)`. Por exemplo, para habilitar um código aprovado em uma instalação, substitua os três valores do comando pelas referências da instalação.

```sql
insert into buddyup.compliment_category (source_catalog, game_id, code)
values ('catalogo-local', '11111111-1111-4111-8111-111111111111', 'teamwork')
on conflict (source_catalog, game_id, code) do update set is_active = true;
```

Para retirar uma opção de novos envios, defina `is_active = false` e preserve seu código para o histórico. Jogos sem categorias ativas retornam `canSend: false`. O site e o app podem traduzir os códigos ao apresentar as opções.
