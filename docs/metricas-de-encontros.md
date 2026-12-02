# Métricas de Encontros

RF-033 conta um aceite por candidatura ou convite aceito e um preenchimento na primeira ocupação de cada vaga. O convite pontual direto registra um aceite. Quando há uma vaga publicada, o aceite pode registrar também seu primeiro preenchimento. A saída de uma pessoa libera a vaga para Encontros e preserva seu primeiro preenchimento no histórico. [Issue #70](https://github.com/lucasccesar/BuddyUp/issues/70)

| Cenário | Aceites | Primeiros preenchimentos |
| --- | ---: | ---: |
| Um convite direto e uma candidatura aceita para uma vaga nova | 2 | 1 |
| Uma vaga preenchida por duas pessoas em momentos diferentes | 2 | 1 |
| Duas vagas da mesma posição ocupadas pela primeira vez | 2 | 2 |

A área corresponde ao fluxo do aceite. Candidaturas usam a área da publicação. Convites usam a área da disponibilidade, inclusive quando ocupam uma vaga vinculada. O primeiro preenchimento fica atribuído ao aceite que ocupou a vaga pela primeira vez.

O Dono consulta os totais em uma sessão web por `GET /v1/admin/metrics/encounters`. Informe `from` e `to` como datas ISO e, opcionalmente, `area`. A consulta inclui o dia `from` e termina no início do dia `to`, no fuso de São Paulo. A API devolve apenas totais. [OpenAPI](../api/openapi.yaml)

A V25 importa aceites com instante preservado e reconstrói as ocupações das vagas a partir dos aceites e saídas registrados. Os novos aceites e seus primeiros preenchimentos entram na mesma transação da interação. Em posições com várias vagas de requisitos iguais, o número é a ocupação da posição logo após o aceite. Reocupar uma vaga reutiliza o número já registrado. [Arquitetura do backend](arquitetura-backend.md)
