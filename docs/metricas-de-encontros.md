# Métricas de Encontros

RF-033 conta um aceite por candidatura ou convite aceito e um preenchimento na primeira ocupação de cada vaga. O convite pontual direto registra um aceite. Quando há uma vaga publicada, o aceite pode registrar também seu primeiro preenchimento. A saída de uma pessoa libera a vaga para Encontros e preserva seu primeiro preenchimento no histórico. [Issue #70](https://github.com/lucasccesar/BuddyUp/issues/70)

| Cenário | Aceites | Primeiros preenchimentos |
| --- | ---: | ---: |
| Um convite direto e uma candidatura aceita para uma vaga nova | 2 | 1 |
| Uma vaga preenchida por duas pessoas em momentos diferentes | 2 | 1 |
| Duas vagas da mesma posição ocupadas pela primeira vez | 2 | 2 |

A área corresponde ao fluxo do aceite. Candidaturas usam a área da publicação. Convites usam a área da disponibilidade, inclusive quando ocupam uma vaga vinculada. O primeiro preenchimento fica atribuído ao aceite que ocupou a vaga pela primeira vez.

O Dono consulta os totais em uma sessão web por `GET /v1/admin/metrics/encounters`. Informe `from` e `to` como datas ISO e, opcionalmente, `area`. A consulta inclui o dia `from` e termina no início do dia `to`, no fuso de São Paulo. A API devolve apenas totais. [OpenAPI](../api/openapi.yaml)

## Retorno por outro aceite

PD-14 conta o retorno de cada pessoa que participou de um aceite no período consultado. A data do primeiro aceite dessa pessoa no período inicia a contagem. O servidor procura outro aceite da mesma pessoa a partir do dia seguinte, no fuso de São Paulo. As janelas incluem até o sétimo e o trigésimo dia. Cada pessoa contribui com um para cada janela em que retornou.

Se Ana teve o primeiro aceite no dia 1 e confirmou outro encontro no dia 4, aparece em `returningPlayersWithin7Days` e `returningPlayersWithin30Days`. Outro aceite no dia 10 conserva esses totais para o mesmo período. Se o primeiro aceite posterior ocorreu no dia 16, aparece só na janela de 30 dias.

O filtro de área seleciona o primeiro aceite do período. O retorno usa qualquer um dos quatro fluxos e pode ocorrer após a data final da consulta se estiver dentro da janela. Quando um segundo relatório inclui esse aceite como o primeiro da pessoa em outro período, ele inicia a contagem desse novo período. As janelas em andamento mostram os retornos registrados até a consulta.

## Persistência

A V25 importa aceites com instante preservado e reconstrói as ocupações das vagas a partir dos aceites e saídas registrados. Os novos aceites e seus primeiros preenchimentos entram na mesma transação da interação. Em posições com várias vagas de requisitos iguais, o número é a ocupação da posição logo após o aceite. Reocupar uma vaga reutiliza o número já registrado. [Arquitetura do backend](arquitetura-backend.md)
