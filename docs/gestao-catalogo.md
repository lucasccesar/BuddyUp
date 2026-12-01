# Lotes e desativação do catálogo

A #23 aplica RF-032 com o mesmo formato XLSX da carga inicial. O importador valida as abas e prepara uma prévia que registra as origens, as quantidades por aba e até dez exemplos de inserções ou alterações por aba. Os exemplos incluem a chave e os valores anteriores e propostos. O catálogo continua disponível durante a revisão.

## Preparar uma prévia

Use o ambiente Python e `BUDDYUP_CATALOG_DSN` da [carga inicial](carga-inicial-catalogo.md) em uma estação de operação autorizada. A API deve ter aplicado a migração V16. A partir da raiz, rode o comando com o caminho do XLSX exportado.

```powershell
& $catalogPython -B backend/catalog/import_catalog.py 'C:\Temp\catalogo.xlsx' --stage-batch
```

O relatório inclui `batchId`, estado, origens, prévia e erros. O comando retorna erro para um lote `INVALID` e guarda o relatório para consulta. Use `--report` para salvar uma cópia local. O arquivo precisa seguir as abas, tipos e referências por origem da planilha unificada.

## Revisar e aplicar

Uma sessão web com cargo Catálogo ou Dono consulta o histórico em `GET /v1/admin/catalog/batches` e a prévia em `GET /v1/admin/catalog/batches/{batchId}`. Aplique a prévia escolhida com `POST /v1/admin/catalog/batches/{batchId}/apply`, a proteção de origem e CSRF e o motivo em `{"reason":"..."}`. As rotas estão no [OpenAPI](../api/openapi.yaml).

A confirmação usa os dados validados na prévia e grava autor, motivo e instante. As linhas da planilha inserem ou atualizam registros pelas chaves de origem, e as linhas ausentes são preservadas. Para desativar em lote, envie o valor booleano `false` na coluna `is_active` dos modos. Uma prévia antiga recebe `409 CATALOG_PREVIEW_STALE` quando o catálogo mudou. Prepare e revise a nova prévia antes de confirmar. Uma confirmação repetida do mesmo lote retorna o registro da aplicação original.

## Desativar um modo

Um operador autorizado também pode usar `POST /v1/admin/catalog/modes/{modeId}/deactivate` com um motivo. Encontros encerra as publicações abertas ou lotadas do modo e as candidaturas e convites que ainda estavam pendentes e vinculados a elas. O motivo é `MODE_DISABLED`. A ocupação e os aceites anteriores continuam no histórico.

As rotas administrativas são específicas da sessão web. O site e os apps instalados continuam lendo publicações e interações pelos campos e estados já contratados. As telas de revisão e histórico do painel pertencem à #24.
