# Notificações

A #46 integra a caixa de avisos, SMTP e push. A caixa recebe convites pontuais e recorrentes, avisos de remoção e de reconfirmação de candidatura, lembretes de vencimento e lembretes de elogio. O aviso registra o recurso de origem, o instante da criação, o prazo conhecido e a primeira leitura. Consulte os requisitos RF-001, RF-004 e RF-023 e os tipos, erros e operações no [OpenAPI](../api/openapi.yaml). [Issue #46](https://github.com/lucasccesar/BuddyUp/issues/46)

## Caixa e preferências

- A conta acessa apenas seus próprios avisos. O identificador recebido no push permite consultar um aviso diretamente. O estado atual do convite e o motivo de encerramento vêm da consulta da interação vinculada. A caixa mantém o aviso após a expiração, o aceite ou a recusa.
- Push começa habilitado por tipo e depende de um dispositivo autorizado. Para novas atividades de amigos, push começa desabilitado. E-mail de atividade começa desabilitado por tipo. A caixa funciona com os dois canais desativados. E-mails de cadastro e de recuperação usam o fluxo de segurança da conta e o mesmo SMTP.
- O app registra o token Expo na sessão nativa. Logout, suspensão, revogação e inatividade impedem novas entregas para esse vínculo. Um token ainda vinculado à sessão válida de outra conta só pode mudar de conta após o desvínculo ou o fim daquela sessão.
- `FRIEND_ACTIVITY_OPENED` identifica uma publicação ou uma disponibilidade aberta por uma amizade aceita. A mesma preferência controla esse tipo em todos os fluxos. A caixa verifica o vínculo original antes de exibir o aviso. [Amizades](amizades.md)

## Entrega e retentativas

O aviso e as tarefas de canal são gravados juntos. Cada push tem um estado por dispositivo e mantém o vínculo com o aviso. Uma falha de SMTP ou Expo é tratada pela fila, com o aviso já disponível para leitura. Antes de transmitir ou repetir uma tentativa, o worker confere a preferência do tipo, o prazo e, para convites, se o aceite continua disponível segundo as regras de Encontros. A inatividade da disponibilidade, por si só, preserva a validade do convite direto.

O push usa o identificador do aviso e uma mensagem breve. O serviço envia o prazo de expiração ao Expo, registra o ticket e agenda a consulta do recibo. Recibos de dispositivo inválido desativam o vínculo correspondente. Um recibo bem-sucedido confirma o recebimento pelo provedor de push. A fila usa entrega pelo menos uma vez, então falhas entre o envio externo e o registro local podem gerar uma entrega repetida. [Fila de tarefas](fila-tarefas.md) · [Envio e recibos do Expo](https://docs.expo.dev/push-notifications/sending-notifications/)

Para avisos de amigos, a entrega também exige a amizade original e a atividade aberta dentro do prazo inicial do aviso. O bloqueio impede novas tentativas de entrega de avisos vinculados a interações do par.

## Configuração e verificação

O SMTP usa as configurações `SPRING_MAIL_*` e o remetente `BUDDYUP_REGISTRATION_FROM` já utilizados pelo backend. O servidor habilita envio para Expo com `BUDDYUP_NOTIFICATIONS_PUSH_ENABLED=true`. Se o projeto Expo exigir autenticação, configure `BUDDYUP_NOTIFICATIONS_EXPO_ACCESS_TOKEN` no servidor. O app obtém o token após a configuração e a autorização do dispositivo na integração das interfaces da #47. As versões já instaladas continuam usando as operações existentes. [Configuração do Expo no app](https://docs.expo.dev/push-notifications/push-notifications-setup/) · [Issue #47](https://github.com/lucasccesar/BuddyUp/issues/47)

Em `backend/`, rode `mvnw.cmd "-Dtest=NotificationHttpTest,NotificationMigrationTest" verify` com Java 21 e Docker. Os testes usam PostgreSQL, SMTP local e respostas simuladas do Expo.

Site e app solicitam os avisos de amigos e a preferência correspondente com `Accept: application/vnd.buddyup.notifications+json, application/problem+json`. Use o mesmo cabeçalho na lista, no detalhe, ao marcar como lido e ao atualizar a preferência. Reinicie a paginação ao trocar o formato. As versões instaladas continuam recebendo os tipos previstos em `application/json`. A integração da caixa nas interfaces está na [issue #47](https://github.com/lucasccesar/BuddyUp/issues/47).

Se instâncias da V22 e da V23 compartilharem o banco durante a atualização, defina `BUDDYUP_NOTIFICATIONS_FRIEND_ACTIVITY_ENABLED=false` nas novas instâncias até substituir as da V22. Depois habilite a criação e as preferências de avisos de amigos com `true`, o padrão. Habilite a ação de bloquear nos clientes depois de atualizar as instâncias.

## Atualizações privadas de moderação

`MODERATION_CASE_UPDATED` entra na caixa da pessoa relatada na abertura de um caso de falta e na caixa dos dois participantes ativos na decisão. O identificador `noShowCaseId` leva ao caso da pessoa autenticada. Push e e-mail ficam desabilitados inicialmente para esse tipo e usam mensagem genérica quando habilitados. A tarefa de abertura deixa de ser elegível quando o caso é contestado, decidido ou perde o prazo de contestação. [Relatos de falta](moderacao.md#relatos-de-falta)

Site e app incluem esse tipo com `Accept: application/vnd.buddyup.notifications.v2+json, application/problem+json` nas mesmas rotas de leitura e preferências. As representações anteriores conservam seus tipos conhecidos. Se versões da V23 e da V24 compartilharem o banco, defina `BUDDYUP_NOTIFICATIONS_MODERATION_CASES_ENABLED=false` nas novas instâncias durante a troca. Habilite o tipo e os fluxos de relato nos clientes depois da atualização.
