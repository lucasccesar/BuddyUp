# Atualizações em tempo real

A #48 valida SSE para avisar o cliente sobre mudanças em conversas e vagas. O servidor mantém uma resposta HTTP aberta para enviar eventos. O cliente continua enviando mensagens e comandos pelas operações REST. Com WebSocket, a retomada e a identificação dos eventos teriam de ser definidas no protocolo da aplicação. SSE já oferece `id` e `Last-Event-ID`. [Issue #48](https://github.com/lucasccesar/BuddyUp/issues/48) · [Padrão SSE](https://html.spec.whatwg.org/multipage/server-sent-events.html)

## Inscrição e acesso

- Em produção, `GET /v1/chats/{interactionId}/events` acompanha a conversa de uma candidatura ou convite. O servidor verifica a participação e aplica os prazos do [chat](chat.md), incluindo a janela de leitura após o fechamento. O exemplo de vagas está disponível no experimento.
- O site usa o cookie de sessão na mesma origem. O app usa `Authorization: Bearer`. O servidor revalida sessão e acesso durante o fluxo sem renovar o prazo por inatividade. A perda da permissão encerra a inscrição.
- Os eventos carregam o identificador do recurso para o cliente buscar o estado atualizado por REST. A resposta usa `text/event-stream` e `Cache-Control: no-store`. Comentários SSE podem manter a conexão em períodos sem atualização. [SSE no Spring MVC](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html#mvc-ann-async-sse) · [Conexões SSE sem eventos](https://html.spec.whatwg.org/multipage/server-sent-events.html#authoring-notes)

## Cursor e reconexão

O PostgreSQL guarda eventos por recurso. A gravação reserva um número crescente atualizando a linha do recurso e grava o evento na mesma transação. Assim, gravações simultâneas no mesmo recurso ficam na ordem em que são confirmadas. Cada instância pode consultar o índice do recurso e ler em ordem os eventos posteriores ao último cursor entregue. Na integração, a mudança de domínio e o evento devem ser confirmados juntos.

Na primeira inscrição, o evento `ready` informa o cursor atual. O cliente pode consultar o detalhe por REST depois de receber `ready`. Ao reconectar, envia o último `Last-Event-ID` recebido e o servidor reproduz os eventos seguintes. O cursor identifica o tipo, o ID do recurso e a posição na sequência. Repetições podem ser ignoradas pelo ID. [Reconexão no padrão SSE](https://html.spec.whatwg.org/multipage/server-sent-events.html#the-last-event-id-header)

Se o histórico já tiver removido eventos que o cliente perdeu, o servidor responde `409 REPLAY_REQUIRED` na abertura. Se detectar uma lacuna após abrir o fluxo, envia `reset` e o encerra. O cliente consulta o estado atual por REST e abre outra inscrição sem o cursor anterior. A janela de recuperação do transporte é independente da retenção e das permissões de leitura das mensagens.

No chat, `resource.changed` indica alteração de mensagem ou avanço da confirmação de leitura. Consulte também `GET /v1/chats/{interactionId}/read-status` ao abrir a conversa, recuperar eventos ou recarregar o estado após perder o cursor. O indicador usa a posição persistida mesmo depois de expirar a janela de recuperação dos eventos.

## Experimento reproduzível

Execute o comando em `backend/` com Java 21 e Docker ativos.

```powershell
.\mvnw.cmd '-Dtest=RealtimeAcrossInstancesTest,ModuleBoundariesTest' verify
```

No Linux e no macOS, use `./mvnw` com os mesmos argumentos. O teste sobe dois servidores HTTP locais, em portas distintas e contextos Spring separados no mesmo processo Java. A troca de eventos entre eles passa pelo PostgreSQL do Testcontainers. O experimento usa o login, as vagas, as candidaturas, os convites e as permissões do backend. As atualizações simuladas e as tabelas do experimento existem apenas no teste.

- Para a vaga e as conversas de candidatura e convite, a instância A grava o evento `1` e a instância B o entrega ao cliente. Enquanto ele está desconectado, A e B gravam os eventos `2` e `3`. Ao reconectar em A com o cursor `1`, o cliente recebe `2` e `3` em ordem e, em seguida, recebe ao vivo o evento `4` gravado em B.
- Uma inscrição sem sessão recebe `401`. Uma conta de fora da conversa e uma conta impedida de acessar a vaga recebem `404`. Encerrar a sessão numa instância também encerra a inscrição aberta na outra.
- Um cursor de outro recurso recebe `400`. Um cursor com eventos já removidos recebe `409`, e a nova inscrição começa pelo cursor atual.

O mesmo teste abre o fluxo de produção em duas instâncias para enviar, editar e recuperar eventos de mensagens reais, conferir a validade do cursor e interromper a entrega após a revogação da sessão. Alterações de mensagens são recuperáveis por uma hora, dentro da janela de acesso à conversa. Ao receber `window.changed`, consulte novamente `closesAt`, `visibleUntil` e `writable`. A validação de capacidade com os clientes fica para a integração das interfaces.
