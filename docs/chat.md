# Chat de Encontros

O backend implementa RF-021, RF-022, RN-012 e RN-013. Cada candidatura ou convite identifica uma conversa privada entre os dois participantes desde a criação da interação. O identificador da conversa é o próprio `interactionId`, inclusive quando ainda está vazia. [Issue #49](https://github.com/lucasccesar/BuddyUp/issues/49)

| Fluxo | Prazo para enviar, editar ou excluir uma mensagem própria |
| --- | --- |
| Candidatura pontual | Enquanto pendente, até o vencimento ou encerramento da candidatura. Após o aceite, mais 30 minutos. Se voltar para reconfirmação, a conversa só reabre quando a pessoa candidata reconfirmar. |
| Convite pontual | Até 30 minutos do envio, inclusive para convites diretos sem vaga. Encerramento anterior da interação antecipa esse prazo. |
| Candidatura recorrente | Enquanto pendente, até o vencimento ou encerramento da candidatura. Após aceite ou recusa, mais 30 minutos. |
| Convite recorrente | Enquanto pendente, até o prazo do convite vinculado à vaga. Após aceite ou recusa, mais 30 minutos. |

A conversa fica disponível para leitura por 30 minutos após o fechamento. A exclusão de uma conta encerra antecipadamente uma conversa ainda aberta e revoga a sessão da pessoa que excluiu a conta. A outra pessoa conserva a janela de leitura. Um bloqueio encerra o envio nos dois sentidos. [Issue #19](https://github.com/lucasccesar/BuddyUp/issues/19)

## Contrato para site e app

- `GET /v1/chats/{interactionId}` retorna `writable`, `closesAt` e `visibleUntil`. Use esses dados para atualizar a interface e as respostas da API para tratar mudanças durante uma ação. A API retorna `409 CHAT_READ_ONLY` enquanto a conversa estiver disponível só para leitura e `404 CHAT_NOT_FOUND` depois de encerrada a visibilidade ou ao consultar uma conversa da qual a pessoa não participa.
- O cliente gera o UUID da mensagem antes de enviar. Pode reutilizar o mesmo ID em caso de perda de resposta. Os participantes consultam o texto atual e as mensagens removidas trazem `text: null`. O envio aceita texto de até 2.000 caracteres.
- O site usa o cookie de sessão e, para comandos, a origem confiável e o token CSRF. O app usa sua credencial Bearer. As rotas foram adicionadas ao contrato e as versões já instaladas podem continuar usando as operações existentes.
- O fluxo SSE avisa sobre mudanças na conversa. Consulte as regras de reconexão no [guia de tempo real](tempo-real.md) e os tipos e erros no [OpenAPI](../api/openapi.yaml).

## Dados e retenção

A migração `V19__create_encounter_chats.sql` define a janela da conversa a partir das interações e dos instantes de exclusão de conta e de bloqueio. `chat_conversation` reserva posições por interação. `chat_message` guarda o texto e a revisão atual. Uma alteração de mensagem e seu aviso em `chat_change` são gravados na mesma transação.

O backend elimina as mensagens sete dias após o fechamento em lotes no PostgreSQL. O contrato interno `ChatEvidence.preserve` permite capturar uma revisão exata enquanto ela estiver visível para a pessoa denunciante. `chat_message_evidence` conserva a cópia mesmo depois de editar, excluir ou expurgar a mensagem. A captura e os comandos de mensagem usam o mesmo bloqueio por conversa. O acesso interno às denúncias será implementado na [issue #63](https://github.com/lucasccesar/BuddyUp/issues/63).
