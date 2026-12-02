# Denúncias e evidências

Os requisitos RF-030 e RN-013 permitem denunciar perfis, publicações pontuais e recorrentes e mensagens de candidaturas ou convites dos quatro fluxos de Encontros. A conta deve estar autenticada e informar o motivo. O recibo contém o identificador e a data da denúncia. [Issue #63](https://github.com/lucasccesar/BuddyUp/issues/63)

| Alvo | Regra de captura |
| --- | --- |
| Perfil | Cópia do nome, nickname, bio e URL do avatar do perfil ativo no momento da denúncia. |
| Publicação | Cópia da revisão que a pessoa denunciante consultou. O acesso segue as regras do detalhe da publicação. |
| Mensagem | Cópia da revisão que a pessoa participante consultou. A denúncia pode ser enviada enquanto a conversa estiver visível, incluindo os 30 minutos após o fechamento. |

Quando uma edição torna a revisão indisponível, a API retorna `409 REPORT_REVISION_UNAVAILABLE`. A pessoa precisa consultar o conteúdo atual para enviar outra denúncia. A captura da mensagem e a edição usam o bloqueio da mesma conversa. A denúncia e a evidência são registradas na mesma transação.

## Consulta interna

As rotas da fila e de acesso à evidência são restritas a sessões web de Moderação e Dono. A fila retorna identificador, tipo e data da denúncia e usa paginação por cursor. Abrir a evidência exige um motivo e prova CSRF. O servidor grava o autor do acesso, o instante e o motivo antes de devolver a evidência e os dados do caso.

As rotas do jogador aceitam sessão web com CSRF ou sessão nativa. O contrato adiciona operações próprias para denúncia e consulta interna, mantendo as rotas que o site e o app já usam. Consulte os tipos de entrada, as respostas e os erros no [OpenAPI](../api/openapi.yaml).

## Persistência

A migração `V20__create_moderation_reports.sql` cria `moderation_report` e `moderation_evidence_access`. Perfis e publicações usam cópias com versão de formato. Para mensagens, o banco exige um vínculo com a evidência da conversa, mensagem, denunciante e revisão informados. A cópia fica disponível para moderação após edições, exclusões e o expurgo de rotina do chat, que ocorre sete dias após o fechamento da conversa.

Prazos de retenção das denúncias, evidências e registros de acesso serão definidos na [issue #68](https://github.com/lucasccesar/BuddyUp/issues/68).

## Medidas sobre conteúdo e contas

A equipe aplica a medida a partir da denúncia. O servidor identifica o alvo pela evidência registrada. A sessão web precisa do cargo de Moderação ou Dono, da origem confiável e da prova CSRF. O registro da medida contém a denúncia, a conta afetada, o autor, o motivo e o instante. Reenviar a mesma medida com o mesmo identificador retorna o resultado registrado e preserva o histórico. [Issue #64](https://github.com/lucasccesar/BuddyUp/issues/64)

| Medida | Efeito |
| --- | --- |
| Ocultar conteúdo | O perfil deixa de ser visível para os demais jogadores. A publicação sai da busca, o detalhe fica indisponível e candidaturas e convites pendentes vinculados são encerrados. A mensagem aparece como indisponível e seu texto fica restrito à evidência autorizada. |
| Remover publicação | Retira a publicação do uso público, encerra as interações pendentes vinculadas e preserva a publicação para os vínculos históricos e a evidência de moderação. |
| Suspender conta | Revoga as sessões web e mobile, impede novos logins e fecha publicações abertas ou lotadas, disponibilidades ativas, candidaturas e convites pendentes nos quatro fluxos. A outra pessoa conserva até 30 minutos de leitura do chat após o fechamento. |
| Revisar idade | Registra o resultado de uma análise manual. A confirmação de idade inferior a 18 anos aplica a suspensão. Resultado elegível ou inconclusivo registra a decisão. |

Só Dono pode suspender outra conta da equipe. A própria conta e contas com cargo Dono são protegidas. A política de mercado e distribuição está na [issue #69](https://github.com/lucasccesar/BuddyUp/issues/69).

O site e o app recebem respostas já previstas para sessão revogada, perfil ou publicação indisponível e mensagem removida. As medidas e seus motivos são registrados na tabela interna `moderation_action` da migração V21. O [OpenAPI](../api/openapi.yaml) descreve a nova operação e seus erros.

No deploy, atualize todas as instâncias do backend antes de usar as novas medidas. Os filtros de perfil e publicação dependem da versão que lê as marcações da V21.

## Relatos de falta

RF-028 e RN-014 valem para candidaturas e convites aceitos nos quatro fluxos de Encontros. Qualquer participante pode relatar a outra pessoa uma vez por interação. O relato contém o horário combinado, entre o aceite e o instante do envio, e uma justificativa. O horário é declarado pelo participante e entra na revisão do caso. O servidor identifica a outra pessoa pela interação e grava os dados do encontro no momento do relato. [Issue #65](https://github.com/lucasccesar/BuddyUp/issues/65)

A pessoa relatada tem sete dias corridos a partir da criação do caso para contestar uma vez. O caso entra na fila ao ser criado. A meta de triagem é de cinco dias de segunda a sexta, no fuso de São Paulo. O cálculo usa dias da semana, sem calendário de feriados. O vencimento dos dois prazos preserva o caso em aberto. Após a triagem, a Moderação pode decidir quando há contestação registrada ou quando termina o prazo de resposta.

### Evidências e decisão

Relato e contestação podem anexar uma revisão de uma mensagem da própria conversa enquanto ela estiver visível. O backend preserva somente a revisão indicada. As duas contas podem consultar o relato, seus prazos e o resultado. A pessoa que contestou também pode ler a própria resposta. Revisões preservadas, justificativas internas e o texto da contestação ficam disponíveis à Moderação e ao Dono em uma consulta com motivo auditado. Um integrante da equipe que participou do encontro precisa de outro moderador para revisar o caso.

O servidor grava quem fez a triagem e quem decidiu, em que momento e com qual justificativa. A contagem interna inclui somente casos `CONFIRMED` associados à pessoa relatada. Um caso aberto ou encerrado como `DISMISSED` contribui com zero. A contagem fica separada dos elogios e serve de base para a política de confiabilidade da [issue #67](https://github.com/lucasccesar/BuddyUp/issues/67).

### API e caixa de avisos

As operações dos participantes ficam em `/v1/no-show-cases`. A fila e o acesso à evidência ficam em `/v1/admin/moderation/no-show-cases`. Na abertura, a pessoa relatada recebe um aviso privado com o prazo. Na decisão, as duas contas ativas recebem um aviso. As mensagens de push e e-mail usam texto genérico. O app abre o caso a partir de `noShowCaseId` e consulta os detalhes com a sessão do participante. [OpenAPI](../api/openapi.yaml) · [Notificações](notificacoes.md)

A migração V24 preserva o vínculo com cada revisão anexada e indexa a fila, o histórico dos dois participantes e a contagem confirmada. Use `mvnw.cmd "-Dtest=ModerationHttpTest,NotificationMigrationTest" verify` em `backend/` com Java 21 e Docker para verificar prazos, decisões simultâneas, evidência e atualização do banco.
