# Fila persistente de tarefas

A issue [#45](https://github.com/lucasccesar/BuddyUp/issues/45) introduz uma fila de tarefas durável em PostgreSQL para trabalho assíncrono. `TaskQueue` aceita tipo, chave de deduplicação, payload JSON, origem opcional e prazo de expiração. Repetir o mesmo tipo e chave retorna o mesmo identificador sem substituir o payload original. A origem guarda o tipo e o ID da atividade que gerou a tarefa.

Workers consultam tarefas em lotes usando `FOR UPDATE SKIP LOCKED` e leases com prazo. Tarefas cujo lease venceu podem ser reclamadas após reinício de um worker. Falhas liberam o lease e agendam nova tentativa com espera exponencial; o máximo é oito tentativas. Tarefas que vencem antes de executar são marcadas como `EXPIRED`; tentativas esgotadas viram `DEAD`.

A entrega é pelo menos uma vez: um worker pode cair depois do efeito e antes de confirmar a tarefa. `TaskHandler` recebe o ID estável da tarefa para deduplicar o efeito no destino. Efeitos internos devem gravar seu marcador idempotente na mesma transação da alteração; integrações externas devem usar o ID como chave de idempotência quando o provedor suportar. Entrega interna e push são tipos de tarefa separados e mantêm estados independentes, ambos vinculados à mesma origem.

Cada tipo de tarefa tem um `TaskHandler`. A fila registra o tipo, o identificador e a tentativa em caso de falha. A #46 usa tarefas separadas para e-mail, envio de push e consulta do recibo. Antes de repetir um envio de convite, o worker consulta se ele ainda pode ser aceito. [Notificações](notificacoes.md)
