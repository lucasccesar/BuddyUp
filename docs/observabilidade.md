# Observabilidade do backend

A [#9](https://github.com/lucasccesar/BuddyUp/issues/9) usa Spring Boot Actuator e Micrometer para coletar métricas por instância. O perfil `observability` habilita a coleta em formato Prometheus e logs JSON no console.

## Verificar localmente

Com o PostgreSQL local em execução, rode o comando abaixo no diretório `backend/`.

```powershell
.\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=local,observability'
```

Abra outro terminal e consulte as duas portas.

```powershell
curl.exe -fsS http://127.0.0.1:8080/readyz
curl.exe -fsS http://127.0.0.1:9091/actuator/prometheus
```

O endpoint de coleta escuta em `127.0.0.1:9091`. Em homologação, configure o coletor para alcançá-lo por uma interface privada ou pelo mesmo namespace de rede. Mantenha a porta de gestão fora do proxy público. Com o perfil ativo, a API oferece `/livez` e `/readyz` na porta da aplicação. Use `/readyz` no health check do proxy para incluir o PostgreSQL. Sem o perfil, o health check local documentado no README continua em `/actuator/health/db`.

## Painel e alertas

1. Configure no Prometheus um job chamado `buddyup-api` com `metrics_path: /actuator/prometheus` e os endereços privados de gestão das instâncias. Inclua o arquivo [buddyup.rules.yml](../monitoring/prometheus/buddyup.rules.yml) em `rule_files`.
2. No Grafana, copie [os arquivos de provisionamento](../monitoring/grafana/provisioning/) para o diretório `provisioning` e coloque [buddyup.json](../monitoring/grafana/dashboards/buddyup.json) em `/var/lib/grafana/dashboards/buddyup`. Defina `BUDDYUP_PROMETHEUS_URL` com o endereço do Prometheus acessível pelo Grafana. Em instalações com outro caminho para o dashboard, ajuste o arquivo do provedor. [Provisionamento do Grafana](https://grafana.com/docs/grafana/latest/administration/provisioning/)
3. Abra **BuddyUp · Observabilidade do backend**. O painel reúne p95 da API e de abertura do chat, conexões de chat, uso do pool do PostgreSQL, erros HTTP, atraso e idade da amostra da fila e falhas de tarefas.

As regras começam com dois minutos de persistência. Elas sinalizam falha na coleta, cinco ou mais erros HTTP 5xx em cinco minutos, tarefa elegível atrasada há mais de 60 segundos e amostra da fila ausente ou com mais de 60 segundos. São valores iniciais para verificar em homologação. O Prometheus mostra o estado dos alertas. O encaminhamento para um canal da equipe depende da configuração de um receptor no ambiente.

Valide a sintaxe e simule disparo e recuperação das regras na raiz do repositório. [Testes de regras no Prometheus](https://prometheus.io/docs/prometheus/latest/configuration/unit_testing_rules/)

```powershell
promtool check rules monitoring/prometheus/buddyup.rules.yml
promtool test rules monitoring/prometheus/buddyup.rules.test.yml
```

O tempo de abertura SSE mede o trabalho do servidor até aceitar a inscrição. O tempo que a conexão fica aberta aparece na duração da requisição HTTP e fica fora do p95 de REST. A fila é amostrada a cada 15 segundos. O atraso conta desde quando a tarefa ficou disponível, incluindo tarefas abandonadas cuja reserva venceu. Tarefas futuras, expiradas e em execução com reserva válida ficam fora do cálculo. As instâncias usam a mesma fila. Por isso, o painel usa o máximo em vez da soma. Confira a idade da amostra antes de interpretar o atraso.

Os logs novos usam `event_name` para marcar `http_request_failed`, `persistent_task_failed` e `task_queue_sample_failed`. A rota usa o molde definido pelo servidor. Os eventos da fila incluem apenas tipo de tarefa e tentativa, quando disponíveis.

## Incidente e retorno

1. Confira `/readyz` e se o coletor alcança cada instância. Verifique se a idade da amostra da fila continua próxima do intervalo de coleta. Uma amostra antiga pode indicar worker ocupado ou problema no banco.
2. Cruze os 5xx e a latência com os logs da instância e com conexões SSE, pool do PostgreSQL e atraso da fila. Se o problema começou em um deploy e persistir, use o procedimento de retorno da [#7](https://github.com/lucasccesar/BuddyUp/issues/7) quando estiver disponível.
3. Após recuperar o serviço, confirme que `/readyz` retorna 200, o coletor volta a receber métricas e os erros e o atraso da fila caem.

Em homologação, use dados fictícios para provocar respostas 5xx e deixar uma tarefa de teste elegível aguardando processamento. Registre no card as evidências do painel, dos logs, do disparo e da recuperação dos alertas. Confira que as séries e os novos logs contêm apenas os campos operacionais descritos acima. Essa validação depende da homologação da [#6](https://github.com/lucasccesar/BuddyUp/issues/6).
