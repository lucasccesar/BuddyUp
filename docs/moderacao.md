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

Prazos de retenção das denúncias, evidências e registros de acesso serão definidos na [issue #68](https://github.com/lucasccesar/BuddyUp/issues/68). As medidas sobre contas e conteúdo pertencem à [issue #64](https://github.com/lucasccesar/BuddyUp/issues/64).
