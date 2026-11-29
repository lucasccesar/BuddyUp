# Leitura e elegibilidade do catálogo (#22)

O catálogo público expõe apenas jogos e modos ativos. `GET /v1/games` e
`GET /v1/games/{gameId}/modes` usam cursor opaco e limite de 1 a 100 itens.
`GET /v1/modes/{modeId}` devolve plataformas, ranks, papéis, servidores,
relações de crossplay, tamanhos de grupo e regras vigentes. Identificadores
internos e `source_catalog` não aparecem nas respostas.

`POST /v1/modes/{modeId}/eligibility` avalia os dados informados sem gravar
estado. O resultado tem `status`, `canProceed` e códigos em `reasons`:

- `INCOMPATIBLE`, `canProceed: false`: existe incompatibilidade explícita,
  como plataforma ou servidor indisponível, crossplay proibido, rank fora do
  conjunto do modo ou tamanho de grupo não permitido.
- `UNVERIFIED`, `canProceed: true`: faltam dados ou o catálogo não afirma a
  compatibilidade. Rank ausente em modo ranqueado gera `RANK_NOT_PROVIDED`;
  essa situação permite continuar com aviso, conforme decisão da #22.
- `ELIGIBLE`, `canProceed: true`: todos os dados relevantes fornecidos têm
  compatibilidade conhecida e não há regra pendente de verificação.

Uma plataforma vinculada ao jogo sem linha em `catalog_mode_platforms` é
`UNKNOWN`; uma linha com `is_available = false` é `UNAVAILABLE`. A ausência
de uma relação entre plataformas distintas em `catalog_mode_crossplay`
também é desconhecida. Regras vigentes em `catalog_mode_eligibility_rules`
contêm texto livre e são devolvidas ao cliente, mas a API não interpreta seu
texto como bloqueio automático: sinaliza `RULE_REQUIRES_VERIFICATION`.
Uma incompatibilidade explícita tem prioridade sobre avisos.

Web e mobile devem usar `canProceed` para habilitar a continuação e
`reasons` para mostrar avisos ou motivos de bloqueio. Clientes já instalados
continuam recebendo `id` e `name` em `/v1/games`; os campos adicionados são
aditivos. Os detalhes e a verificação são rotas novas. O contrato completo
de campos e erros fica em `api/openapi.yaml`.
