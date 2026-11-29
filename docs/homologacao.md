# Homologação isolada

A issue [#6](https://github.com/lucasccesar/BuddyUp/issues/6) prepara um ambiente de homologação em um host Linux com Docker Compose. O workflow de deploy publica **somente** em `/srv/buddyup-homolog`; não há etapa de produção. O site responde em `https://<BUDDYUP_STAGING_HOST>` e encaminha `/v1/*` para a API interna.

## Preparar o host

1. Reserve um host de homologação e um domínio próprio, apontando o DNS para esse host. Libere as portas TCP 80 e 443. Instale Docker com Compose v2 e `rsync`. Crie `/srv/buddyup-homolog` com permissão de escrita para o usuário de deploy. A conta de deploy deve conseguir executar `docker compose`.
2. Copie `.env.homolog.example` para `/srv/buddyup-homolog/.env.homolog`, preencha todos os campos vazios e restrinja a leitura ao usuário de deploy. Gere senha de banco e chave de código de cadastro **exclusivas** de homologação. A configuração recusa valores vazios. Não reutilize segredos nem dados de produção.
3. Configure o ambiente `homolog` no GitHub. Defina as variáveis `HOMOLOG_SSH_HOST`, `HOMOLOG_SSH_USER` e `HOMOLOG_DOMAIN`; este último deve coincidir com `BUDDYUP_STAGING_HOST` no arquivo do host. Guarde `HOMOLOG_SSH_PRIVATE_KEY` e a chave pública do host em formato `known_hosts` como `HOMOLOG_SSH_KNOWN_HOSTS`. Depois de testar o acesso, defina `BUDDYUP_HOMOLOG_ENABLED=true` como variável do repositório. Enquanto ela estiver ausente, o deploy é ignorado.
4. Faça o primeiro deploy pelo workflow **Publicar homologação** na `main`. Os merges seguintes publicam automaticamente em homologação, e a verificação final consulta `/healthz` pela URL pública. O workflow não cria nem altera produção.

O banco da homologação tem nome, volume, usuário e senha próprios. A API não expõe a porta do PostgreSQL. O Mailpit recebe todos os e-mails de teste, impedindo envio a endereços reais; sua interface só é publicada no loopback do host, na porta `18026`. Acesse-a por túnel SSH quando precisar conferir códigos. Crie apenas contas e atividades fictícias. Nunca restaure um backup de produção nesse banco.

## Verificar a entrega

1. Execute `docker compose --env-file .env.homolog -f compose.homolog.yaml config -q` no host para validar a configuração.
2. Abra `https://<BUDDYUP_STAGING_HOST>` e confirme a página BuddyUp. Consulte `https://<BUDDYUP_STAGING_HOST>/healthz` e confirme HTTP 200 com `{"status":"UP"}`.
3. Em um PR que altere apenas `web/`, confira **Áreas alteradas** e **Web**; **Backend** e **Mobile** devem terminar com sucesso sem instalar dependências ou gerar builds. Em uma alteração de `api/`, as três áreas devem rodar. O workflow inteiro é disparado para todos os PRs à `main`, evitando checagens obrigatórias pendentes por filtro de caminho.
4. Confirme que o banco e a chave de homologação diferem dos ambientes local e de produção e que um merge para `main` não aciona qualquer publicação em produção.

A hospedagem permanente, capacidade e custo são decisões da [issue #8](https://github.com/lucasccesar/BuddyUp/issues/8). Este ambiente é a base isolada para testes integrados da versão 1.0.
