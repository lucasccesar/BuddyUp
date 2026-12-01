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
