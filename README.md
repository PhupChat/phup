# Phup

App de conversas da Kobbo.

- `android/`: app em Kotlin com Jetpack Compose
- `crypto/`: criptografia de ponta a ponta em Rust, com OpenMLS; roda dentro do app
- `server/`: servidor em Rust, com Axum e PostgreSQL

## Criptografia

- Cada aparelho cria as próprias chaves, e as secretas nunca saem dele. O servidor guarda só as públicas.
- Cada conversa usa um grupo MLS (RFC 9420) com um aparelho de cada pessoa. As chaves são trocadas a cada 7 dias ou 500 mensagens.
- Esse grupo de chaves nunca muda por dentro. Quando alguém entra, sai ou troca de aparelho, o servidor aposenta o atual, e a próxima mensagem já sai em um novo. Quem entra não abre o que veio antes, e quem sai não abre o que vem depois.
- Um grupo com um agente de IA é a exceção: as chaves do agente ficam no servidor, que lê o que é escrito ali. Veja [Agentes de IA](#agentes-de-ia).
- O nome do grupo viaja dentro das mensagens cifradas. O servidor conhece só os participantes, no máximo 50.
- O servidor é uma fila: guarda o envelope cifrado e o apaga quando ele chega. **O histórico existe só no aparelho**, em SQLite.
- Fotos e áudios são cifrados no aparelho com uma chave própria (AES-256-GCM), que viaja dentro da mensagem. O servidor guarda os bytes cifrados até todas as pessoas da conversa baixarem, por no máximo 30 dias.
- Um arquivo (até 100 MB) vai do mesmo jeito, em partes de 2 MB, para uma falha de rede não recomeçar tudo. Até 10 MB ele baixa sozinho; acima disso, espera um toque.
- Um vídeo é um arquivo que toca na conversa. Antes de sair, o aparelho o regrava em H.264 com até 720 pontos no lado menor e cerca de 2 Mbps, sem o lugar da gravação, e a miniatura vai dentro da mensagem. O limite é de 10 minutos. As versões até a 1.4 o recebem como um arquivo `.mp4`, com a legenda no nome.
- A localização em tempo real começa com uma mensagem cifrada, que leva uma chave própria. As posições seguintes não são mensagens: cada uma substitui a anterior no servidor, cifrada com essa chave, e some depois do prazo. O caminho percorrido não fica guardado.
- Os lugares de um grupo, quem avisa em cada um e cada chegada ou saída são mensagens cifradas. Quem percebe a chegada é o próprio celular: veja [Lugares do grupo](#lugares-do-grupo).
- Stickers e GIFs da galeria ou do teclado vão como as fotos. Um GIF da busca é diferente: o Klipy exige que cada aparelho o carregue direto dele, então a mensagem cifrada leva só o endereço, e quem abre a conversa mostra o próprio IP ao Klipy. O app recusa endereços de qualquer outro lugar.
- A prévia de um link é montada pelo aparelho de quem manda e vai dentro da mensagem cifrada. O servidor não vê o link, e quem recebe não visita a página. O site conhece o endereço IP de quem escreveu o link, e dá para desligar isso em Você > Privacidade.
- Um contato da agenda vai com o nome e o número que a pessoa escolheu, e nada mais.
- Conversas fixadas, listas e vínculos com contatos do celular ficam só no aparelho e no backup cifrado. O app não pede a permissão de ler a agenda: o sistema entrega só o contato escolhido, e o app copia só o nome e os números dele. Com um contato vinculado, o botão de ligar pergunta se a chamada é pelo Phup ou pelo celular; na segunda, o app só abre o telefone com o número.
- A busca nas conversas acontece no aparelho, sobre o histórico guardado nele. O servidor não fica sabendo o que foi procurado.
- Favoritos, conversas silenciadas, marcadas como não lidas e avisos personalizados também ficam só no aparelho e no backup cifrado, menos os sons, que são de cada celular. O servidor acorda o aparelho do mesmo jeito, e é o app que decide se avisa.
- Fotos de perfil e de grupo também viajam dentro das mensagens cifradas. O servidor não guarda nenhuma, então ela precisa ser escolhida de novo em um aparelho novo. Só recebe a sua foto quem já recebeu alguma mensagem sua.
- Um Momento sobe cifrado uma vez só, e a chave dele vai em uma mensagem para cada pessoa escolhida. O servidor guarda a foto por 24 horas e sabe quem publicou, mas não o que é nem quem a chave alcança por ali.
- Respostas e reações também são mensagens cifradas. A mensagem agendada espera no aparelho, que a cifra e envia na hora marcada: o servidor não sabe que ela existe, e por isso o celular precisa estar ligado e com internet.
- Chamadas de voz e vídeo são combinadas por mensagens cifradas, que levam a impressão digital das chaves do som e da imagem. Os dois vão cifrados (DTLS-SRTP) direto entre os dois aparelhos ou, quando a rede não deixa, pelo coturn, que os repassa sem conseguir ver nem ouvir. Se vão direto, cada aparelho conhece o endereço IP do outro.
- Em uma chamada em grupo, cada par de aparelhos tem a própria conexão, cifrada como nas chamadas a dois, e nada passa por um servidor de mídia. Por isso cabem até 8 pessoas em voz e 4 com vídeo. As mensagens que combinam as conexões vão para o grupo inteiro: o aparelho de quem não entrou também as recebe, e nelas estão os endereços IP de quem entrou. O app não os mostra.
- Apagar para todos é um pedido cifrado, que o app de quem recebeu cumpre. Quem já viu a mensagem pode ter guardado uma cópia.
- Editar também é um pedido cifrado, e só vale para o que a própria pessoa escreveu. O app oferece isso por 15 minutos, e a mensagem fica marcada como editada nos dois lados. Quem está na versão 1.4 ou anterior recebe o texto novo como uma resposta à mensagem original.
- Encaminhar cria uma mensagem nova, com a marca de encaminhada e sem dizer de quem ou de qual conversa ela veio. Um arquivo é cifrado de novo, com outra chave, e sobe outra vez.
- As fotos são regravadas antes de sair, sem localização nem outros dados da câmera.
- A conversa consigo não usa o servidor: fica só no aparelho e funciona sem internet.
- Uma conta fica em um aparelho por vez. Entrar em outro encerra o anterior, avisa os contatos e reenvia o que ele não tinha recebido. O [navegador](#phup-no-navegador) não é outro aparelho: ele mostra o que está no celular.
- O código de segurança, no topo da conversa ou em cada pessoa do grupo, mostra se alguém trocou as chaves no caminho. No perfil ele vira um desenho (`ui/Seal.kt`), igual nos dois celulares: a conta que leva dos números ao desenho não pode mudar entre versões.

O que ela não cobre:

- O Google sabe quando o aparelho recebe um aviso.
- Pelo tamanho e pela sequência das mensagens, o servidor pode perceber que houve uma chamada, e o coturn vê os endereços IP, a hora, a duração e a quantidade de dados das que passam por ele, o que revela se houve vídeo.
- O servidor sabe que alguém mostra a localização, a quem e por quanto tempo, mas não onde.
- Os mapas vêm do OpenFreeMap (dados do OpenStreetMap), que vê o endereço IP e a região pedida, sem saber de quem é a localização.
- O servidor sabe quem conversa com quem, quem está em cada grupo, quando e o tamanho aproximado das mensagens.
- Quem está no grupo é o servidor que diz. Um servidor mal-intencionado poderia incluir alguém, mas não em segredo: a pessoa aparece na lista e em um aviso na conversa.
- O banco do aparelho não tem senha própria: depende do bloqueio de tela e da proteção do Android.
- Sem o backup ligado, perder o aparelho é perder as conversas. As fotos, os vídeos, os áudios e os arquivos delas nunca entram no backup.
- O servidor pode apagar o backup ou devolver um mais antigo, mas não abri-lo nem alterá-lo. A proteção depende da força da senha.
- Quando há uma página do Phup aberta em um navegador, o servidor sabe disso e vê o tamanho e a hora dos pacotes, mas não o que levam. O código da página vem do próprio servidor: quem o invadisse poderia trocá-la por outra que mostrasse as conversas a mais alguém. O app da loja não tem esse risco.
- O projeto não passou por auditoria externa.

## QR code

Cada pessoa tem o seu em Você > Meu QR code. Ele leva só o endereço `https://phup.com.br/u/usuario`. Lido dentro do app, já abre a conversa. Lido pela câmera do celular, abre essa página, que chama o app por `phup://u/usuario`; aí o app pergunta antes, porque qualquer site pode ter um endereço desses. Nos dois casos quem abre a conversa é o mesmo pedido de quando se digita o usuário, então a aprovação do guardião continua valendo.

O endereço antigo, `phup.kobbo.com.br`, precisa continuar no ar: as versões do app até a 56 falam com o servidor por ele, e o app ainda aceita os QR codes que o levam.

## Phup no navegador

Fica em `phup.com.br/web`. A pessoa abre a página no computador, lê o QR code em Você > Phup no navegador e passa a ver as conversas ali.

O navegador trabalha **por meio do celular**, que precisa estar ligado e com internet. A página não tem conta, histórico nem chaves de conversa: ela mostra o que está no celular e pede a ele que envie. No Android, o app atende mesmo fora da tela, com um aviso fixo enquanto a página está aberta. No iPhone, só com o Phup aberto.

- O QR code leva um segredo de 32 bytes que o servidor nunca vê. Com ele, o celular manda à página uma chave só daquela ligação. O navegador a guarda sem poder lê-la, só usá-la.
- A cada visita, os dois lados sorteiam números e tiram deles chaves novas (HKDF-SHA256). Os pacotes vão com AES-256-GCM e numerados: um repetido, alterado ou fora de ordem não abre. Quem roubar a chave da ligação e tiver gravado os pacotes consegue abri-los: não há sigilo futuro entre o navegador e o celular, como há entre os celulares.
- O servidor repassa os pacotes e não guarda nenhum. A ligação vence depois de 30 dias sem uso, e cada conta pode ter 4.
- O código só vale na tela própria do app, que pede uma confirmação. O leitor de QR code dos amigos não o aceita, para ninguém ligar um navegador por engano.
- Os detalhes de uma conversa e a pesquisa nela também vêm do celular, a cada pedido. Um app mais antigo que a página avisa que precisa ser atualizado.
- Nenhuma mensagem fica guardada no navegador. Fechar a página apaga tudo, menos a ligação.

Por enquanto, a página não faz chamadas nem mostra momentos, não grava áudio, não manda stickers e não administra grupos. Um vídeo escolhido no computador vai como arquivo, sem ser comprimido.

O código está em `server/browser` (React e Tailwind), e o `Dockerfile` já o compila. As duas pontas da conversa são `server/browser/src/lib/cipher.ts` e `protocol.ts`, na página, e `BrowserCipher.kt` e `BrowserMessages.kt`, no app: mudar uma pede mudar a outra. Para mexer na página:

```sh
cd server/browser
npm ci
npm run build                 # o servidor lê de WEB_DIR=browser/dist
npm run dev                   # ou com atualização na hora, em localhost:5173/web
```

O serviço do Android que atende a página é do tipo `remoteMessaging`, que precisa ser declarado no Play Console, em Conteúdo do app > Permissões de serviço em primeiro plano.

## Confirmação de leitura

Segure uma mensagem sua e toque em "Dados da mensagem" para ver quem a leu, quem só a recebeu e a quem ela ainda não chegou, com a hora.

- **Desligar vale para os dois lados** (Você > Privacidade). Quem desliga não mostra que leu e não vê quem leu, nas conversas a dois e nos grupos. A entrega continua aparecendo. A escolha é da conta e quem a aplica é o servidor, então vale também para quem conversa por uma versão antiga do app.
- **O que já foi mostrado fica.** Quem viu que a pessoa leu, antes de ela desligar, continua vendo.
- **Ligar de novo não conta o que foi lido antes.** Mas a leitura é um ponto na fila: ao ler a próxima mensagem, as anteriores daquela conversa também passam a constar como lidas.
- **Em um grupo, os dois riscos ficam azuis quando todos leram.** Com alguém que desligou a confirmação, eles não ficam. A tela mostra quem leu e não diz quem desligou.
- O servidor guarda as horas por 30 dias (`server/src/receipts.rs`). Depois, a tela diz só se a mensagem chegou e se foi lida.

## Lugares do grupo

Um grupo pode ter até 10 lugares, como casa e escola, e ser avisado quando alguém chega a um deles ou sai (Grupo > Lugares).

- **Cada pessoa liga o próprio aviso, em cada lugar.** Começa sempre desligado, inclusive em um lugar novo, em um celular novo e em um backup restaurado. O grupo vê quem avisa, e sabe quando alguém liga ou desliga. Ninguém liga o aviso de outra pessoa.
- **O que sai do celular.** Só o nome do lugar, se foi chegada ou saída e a hora, em uma mensagem cifrada. O caminho e a posição não saem, e o servidor não sabe que o lugar existe.
- **Quem vigia é o sistema.** No Android, o Google Play Services (`location/SpotHost.kt`); no iPhone, o Core Location. Eles acordam o app na borda do círculo, de 100, 200 ou 500 metros, e isso pode levar alguns minutos. No Android, chegar é ficar um minuto, para passar em frente não contar. O iPhone aceita 20 lugares por app, então esse é o limite de cada pessoa, somando os grupos.
- **A primeira leitura não avisa.** Ligar o aviso já dentro de casa não diz que a pessoa chegou: o grupo só passa a ver que ela está lá.
- **O mapa.** Grupo > Lugares abre um mapa com a foto de cada pessoa no lugar em que ela avisou que está (`ui/GroupMapScreen.kt`). Quem está fora dos lugares não aparece, a não ser que esteja mostrando a localização em tempo real na conversa. O mapa não faz o celular de ninguém ler ou mandar a posição.
- Qualquer participante cadastra um lugar. Só quem o cadastrou e quem administra o grupo o tiram.
- Quem não quer ser avisado desliga "Chegadas e saídas" nas notificações do grupo, e elas só aparecem na conversa.
- As versões até a 1.4 ignoram tudo isso, e jogam fora os lugares que recebem. Por isso, depois de atualizado, o app pede os lugares a cada grupo uma vez. Quem cadastrou cada lugar o conta de novo, e quem avisa nele também, mesmo com o app fechado, se o aparelho acordar.

O que ele não garante: um celular desligado, sem internet, sem localização ou, no iPhone, com o app fechado à força pode avisar tarde ou não avisar. Não serve para emergências.

As lojas pedem mais por causa da localização com o app fechado:

1. No Play Console, em Conteúdo do app > Permissões sensíveis > Localização, declare o uso ("avisar o grupo quando a pessoa chegar aos lugares que escolheu ou sair deles") e mande um vídeo de até 30 segundos com a tela Lugares, a explicação do app e a pergunta do Android. O Google [pode recusar versões novas](https://support.google.com/googleplay/android-developer/answer/9799150) sem isso.
2. Na revisão da Apple, explique nas notas por que o app pede "Sempre" e como chegar à tela.

## Backup

É opcional e fica em Você > Backup. O histórico de texto é compactado e cifrado no aparelho com uma chave aleatória (AES-256-GCM). Essa chave vai junto, trancada por outra que sai da senha com Argon2id (64 MB, 3 passadas). O servidor guarda uma cópia por conta, de até 20 MB, e nunca recebe a senha: se ela for esquecida, a cópia não abre.

O app repete a cópia uma vez por dia, quando está aberto, e oferece a restauração ao entrar em um aparelho novo.

## Guardião

Quem tem menos de 16 anos só conversa depois que um adulto se vincula à conta como guardião. Dos 16 aos 18, o vínculo é opcional. O guardião aprova cada contato e cada grupo, e pode mudar de ideia depois. Ele não lê as mensagens, que seguem cifradas de ponta a ponta, e não vê o nome dos grupos, que o servidor também não conhece.

A regra depende da data de nascimento, lida de um documento pela Didit quando a variável `DIDIT_API_KEY` existe. Uma selfie vai junto, para mostrar que o documento é da própria pessoa: a Didit confere se ela foi tirada na hora e compara o rosto com o do documento. As fotos passam pelo servidor sem serem gravadas, e a Didit recebe o pedido de não guardá-las. Sem a variável, o app não mostra nada disso, e enquanto a data estiver vazia a conta funciona como antes.

Com ela, cada conta nova tem 72 horas para confirmar a idade, e quem já usava o Phup tem 30 dias, contados de quando o servidor inicia com a chave. Depois do prazo, a pessoa ainda lê e recebe, mas o servidor recusa mensagens, conversas e grupos novos (`age_required`). Iniciar o servidor sem a chave apaga os prazos. A conta de `REVIEW_LOGIN` não tem prazo. Se o crédito da Didit acabar, ninguém consegue confirmar a idade: acompanhe o saldo. Cada conferência completa faz três chamadas (selfie, documento e comparação) e custa uns US$ 0,25 a 0,30; uma selfie recusada para na primeira, de US$ 0,05. Antes de ligar em produção, desligue o uso dos dados para treinar modelos no painel da Didit, em Organization Settings > General > Privacy and data use: a política de privacidade promete isso, e a Didit deixa ligado por padrão.

Só `server/src/didit.rs` conhece a Didit. Para trocar de serviço, basta outro `read` que receba as fotos e devolva a data de nascimento ou o motivo da recusa.

Para testar um documento e uma selfie, sem banco e sem guardar nada:

```sh
cd server
DIDIT_API_KEY=... cargo run --example documento -- selfie.jpg frente.jpg verso.jpg
```

## Agentes de IA

Quem administra um grupo pode colocar nele um agente de IA, ao criar o grupo ou depois. Há cinco prontos: Lia (família), Nico (finanças), Malu (viagens), Gui (festas e encontros) e Nina (estudos). Para chamar um deles, escreva @ e o nome. O texto de cada um está em `server/src/agents/kinds.rs`. Cada grupo tem no máximo um, para dois agentes não conversarem entre si.

**A conversa de um grupo com agente não é só das pessoas dele.** O agente é um participante a mais, com chaves próprias, mas essas chaves ficam no servidor. Ele lê tudo o que é escrito e pode ver as fotos mandadas depois que entra, e a parte recente da conversa vai para a Vultr, que roda o modelo. O app conta isso antes de colocar o agente, no aviso da conversa e nos dados do grupo, e o próprio agente se apresenta. Tirá-lo encerra a leitura. Os outros grupos e as conversas a dois não mudam em nada.

- **Iniciativa.** Ele espera uma pausa na conversa e decide se tem algo útil a dizer; o normal é ficar em silêncio. Também olha o grupo às 8h, avisa de compromissos das agendas ligadas e manda os lembretes que marcou. Fora das 7h às 22h, não puxa assunto. As horas são de Brasília.
- **Limites.** Fala no máximo 6 vezes por dia sem ser chamado e faz até `AGENT_DAILY_CALLS` pedidos ao modelo por dia em cada grupo (60 se vazio).
- **Lembretes.** Quem está no grupo vê em Dados do grupo o que ele marcou para lembrar. Para mudar, é só pedir a ele.
- **Formatação.** O modelo escreve em Markdown simples, e o servidor o separa em texto limpo e destaques (`server/src/agents/style.rs`). Assim as versões antigas, os avisos e a busca mostram o texto sem marcas, e o app desenha as listas e o negrito.
- **Respostas prontas.** Uma pergunta dele pode vir com até 3 botões. Um toque manda aquele texto como resposta da pessoa. Eles somem para quem já escreveu algo depois, ou em um dia. As versões antigas mostram só a pergunta.
- **Memória.** Até 80 mensagens dos últimos 7 dias, anotações e lembretes, cifrados no banco com uma chave tirada do `PHUP_SECRET`. Trocar o `PHUP_SECRET` faz os agentes pararem: remova-os e coloque de novo.
- **Fotos.** As novas vão com a conversa para o modelo, até 3 por pedido. Quando alguém fala com ele, vão também as dos últimos 2 dias e aquelas a que a pessoa respondeu. O servidor guarda a foto cifrada enquanto a mensagem estiver na memória dele. Um agente que entrou quando ainda não via fotos avisa o grupo antes de abrir a primeira. Se o modelo recusar as fotos, ele responde sem elas e diz que não abriram.
- **O que ele não faz.** Não abre vídeos, áudios nem arquivos, não vê a localização, não abre os links mandados no grupo, não ouve chamadas e não conversa a dois.
- **Adolescentes.** Em um grupo com alguém sob guarda, só o guardião pode colocar o agente, e ele não abre fotos. Contas com guardião não ligam a agenda.

Para ligar, crie a chave em Vultr > Serverless Inference e escolha um modelo que use ferramentas e, para as fotos, que enxergue:

```sh
cd server
export VULTR_INFERENCE_KEY=...
cargo run --example agente              # lista os modelos
cargo run --example agente -- <modelo>  # diz se ele serve e se vê fotos
```

Depois, preencha `VULTR_INFERENCE_KEY` e `AGENT_MODEL`. Sem as duas, o app não mostra os agentes, e os que já existem ficam calados. Só `server/src/agents/mind.rs` conhece o serviço: qualquer um com a API no formato da OpenAI serve, com `AGENT_URL`.

**Pesquisa na internet.** Crie uma chave em [brave.com/search/api](https://brave.com/search/api/), no plano Search, e preencha `BRAVE_SEARCH_KEY`. Cada mil pesquisas custam US$ 5, e há US$ 5 de crédito grátis por mês (valores de dezembro de 2026). Cada grupo pode fazer `AGENT_DAILY_SEARCHES` por dia (10 se vazio). Só o texto da busca sai daqui, sem o grupo nem quem perguntou, e o modelo é instruído a não pôr nele dados pessoais. A Brave o guarda por até 90 dias. Os agentes que já estão em grupos avisam antes de começar a pesquisar. Só `server/src/agents/web.rs` conhece o serviço.

**Lugares no mapa.** Com a mesma chave, o agente procura um lugar pelo nome ou pelo endereço e o manda ao grupo como uma localização, que o app mostra em um mapa com o caminho. O ponto vem sempre da busca, nunca do modelo. São até 3 lugares por fala, e o limite por dia é o mesmo `AGENT_DAILY_SEARCHES`, contado à parte das pesquisas.

**Google Agenda.** No Google Cloud, ative a Google Calendar API, configure a tela de consentimento com o escopo `calendar.events.readonly` e crie um cliente OAuth do tipo "Aplicativo da Web", com o redirecionamento `https://phup.com.br/agenda`. Preencha `GOOGLE_CLIENT_ID` e `GOOGLE_CLIENT_SECRET`. Esse escopo é sensível: até o Google verificar o app, só contas de teste conseguem ligar a agenda. Cada pessoa liga a sua, só para leitura, e o que ela marcou como particular aparece como "ocupado".

## Servidor

O login é por código de 6 números enviado por e-mail, sem senha. As mensagens entram por HTTP e saem por WebSocket.

Para rodar no computador:

```sh
cd server
docker run -d --name phup-db -e POSTGRES_PASSWORD=dev -p 5432:5432 postgres:17-alpine
export DATABASE_URL=postgres://postgres:dev@localhost:5432/postgres
export PHUP_SECRET=$(openssl rand -hex 32)
export PHUP_DEV_LOG_CODES=true   # o código aparece no log em vez de ir por e-mail
cargo run
```

`cargo test` usa o mesmo `DATABASE_URL` e cria um banco separado para cada teste.

Para publicar, use `server/docker-compose.yml` com as variáveis de `server/.env.example`. A imagem é montada a partir da raiz do repositório, porque o servidor também usa a pasta `crypto/`. O servidor roda em **uma réplica só**: os eventos em tempo real ficam na memória do processo.

### Painel de administração

Fica em `/admin`, no mesmo servidor, e só existe quando a variável `ADMIN_EMAILS` tem o e-mail de quem administra (vários, separados por vírgula). Cada um entra com um código enviado por e-mail, e a sessão dura 12 horas. Tirar o e-mail da variável encerra o acesso.

O painel mostra os números do serviço, as denúncias e as contas, e permite suspender, reativar e desconectar. Tudo o que é feito fica no Registro. O servidor não consegue ler as conversas, e o painel também não mostra com quem cada pessoa fala.

**Monitoria.** O próprio servidor se mede, sem nenhum serviço de fora. A tela mostra pedidos, falhas e tempo de resposta por rota, se o e-mail, o Firebase, a Apple, o coturn e os outros serviços respondem, o disco, a memória e o processador da máquina, quando o servidor ficou fora do ar e os avisos e erros do log. O que pede atenção vira um número ao lado de Monitoria no menu.

- Só há somas a cada 5 minutos, guardadas por 30 dias no nosso banco. Uma rota aparece pelo molde (`/v1/chats/{id}/messages`), nunca com o endereço pedido, e nada diz de quem foi o pedido.
- Antes de uma mensagem de erro ser guardada, saem dela e-mails, números longos, chaves, caminhos de endereços e quase tudo o que vem entre aspas (`server/src/monitor/scrub.rs`). Nomes soltos no texto não são reconhecidos: não escreva dados de ninguém em um `tracing::warn!` ou `tracing::error!`.
- Os tempos são faixas: "até 150 ms" quer dizer entre 100 e 150.
- Ela roda dentro do servidor. Se ele cair, a tela cai junto, e a queda aparece em "Fora do ar" quando ele voltar. Ela não vê falhas dentro do app nos celulares.
- Para medir outro serviço de fora, envolva a chamada com `app.monitor.watch(Service::..., ...)`.

**Lojas.** Mostra as versões do Google Play e da App Store, em que pé está a revisão de cada uma e as avaliações, consultadas a cada 15 minutos. Uma versão recusada, ou que espera alguém enviar ou liberar, vira um número ao lado de Lojas no menu. O servidor só lê: publicar, responder e declarar continuam nos sites das lojas.

- **Google Play.** Usa a conta de serviço de `FCM_SERVICE_ACCOUNT`. No Play Console, em Usuários e permissões, convide o e-mail dela só para o Phup, com as permissões de ver informações do app e de responder a avaliações, que o Google [exige até para ler](https://developers.google.com/android-publisher/reply-to-reviews). Não dê as de publicar. A Google Play Developer API precisa estar ativa no projeto, o que o `preparar-google.sh` já faz.
- **App Store.** Em Users and Access > Integrations, crie uma chave de equipe com o acesso Developer e preencha `APPSTORE_KEY` (o `.p8` em base64), `APPSTORE_KEY_ID` e `APPSTORE_ISSUER_ID` no servidor. Não use a chave Admin que está no GitHub: ela dá acesso à conta toda.
- **O que não dá para ver.** O Google só entrega avaliações com comentário e da última semana, e não informa a nota média nem, aqui, a porcentagem de uma publicação parcial. A Apple não entrega o motivo de uma recusa.
- As avaliações ficam no nosso banco por até um ano, sem o nome de quem escreveu, e somem se forem apagadas na loja enquanto ainda aparecem na consulta.

O código está em `server/admin`: React, Tailwind e os componentes do [shadcn/ui](https://ui.shadcn.com). O `Dockerfile` já o compila junto com o servidor. Para mexer nele:

```sh
cd server/admin
npm ci
npm run build                 # o servidor lê de ADMIN_DIR=admin/dist
npm run dev                   # ou com atualização na hora, em localhost:5173/admin
```

### Chamadas

`server/turn/docker-compose.yml` é o coturn, que liga dois aparelhos quando eles não se alcançam direto. Ele repassa o som e a imagem já cifrados. Publique como um serviço separado, com a variável `TURN_SECRET` (`openssl rand -hex 32`), e ponha **o mesmo valor** no servidor do Phup. Ajuste os endereços IP para os do seu servidor.

Cada lado manda no máximo 1,2 Mbps de vídeo. Uma hora de chamada com as duas câmeras, quando passa pelo coturn, usa até uns 2 GB do servidor, somando entrada e saída. Em grupo, cada pessoa divide esse mesmo teto entre as outras: com 4 câmeras, são até uns 4,5 GB por hora se todas passarem pelo coturn.

Libere no firewall 3478 (TCP e UDP) e 49160 a 49660 (UDP). Com o ufw:

```sh
sudo ufw allow 3478/tcp
sudo ufw allow 3478/udp
sudo ufw allow 49160:49660/udp
```

## App

Para compilar, além do Android SDK, é preciso ter o NDK e o Rust:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk --version 4.1.2 --locked
cd android
./gradlew installDebug
```

O app usa o servidor de `phup.apiUrl`, em `android/gradle.properties`. Para outro endereço:

- `-Pphup.apiUrl=http://10.0.2.2:8080`: servidor neste computador, visto pelo emulador
- `-Pphup.apiUrl=`: sem servidor, com dados fictícios

Fora do emulador, o endereço precisa ser HTTPS. A cada mudança em `android/` ou `crypto/` na `main`, os testes rodam e o APK sai no artefato `phup-apk`, e o pacote para o Google Play, em `phup-play-store`.

### Assinatura

O Android só instala uma versão por cima da outra se as duas tiverem a mesma assinatura. Crie a chave uma vez, guarde uma cópia em lugar seguro e nunca a coloque no repositório:

```sh
keytool -genkeypair -keystore phup.jks -alias phup -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Phup"
base64 -w0 phup.jks
```

No GitHub, em Settings > Secrets and variables > Actions, crie os segredos `PHUP_KEYSTORE_BASE64` e `PHUP_KEYSTORE_PASSWORD`.

### Envio à loja

Quando a ligação abaixo estiver feita, cada mudança em `android/` ou `crypto/` na `main` vai para o teste interno do Google Play. Para o público, só pelo botão: Actions > Publicar na loja > Run workflow, com a porcentagem das pessoas que recebem a versão, ou `pausar`. A primeira publicação precisa ser para todos (100).

O número da versão sobe sozinho. O nome (`versionName`) e as novidades, em `android/loja/novidades/pt-BR.txt`, mudam à mão.

Para ligar, uma vez só:

1. Crie o app no Play Console e envie a primeira versão à mão, no teste interno.
2. No [Cloud Shell](https://shell.cloud.google.com), com a conta dona do projeto no Firebase, rode:

   ```sh
   curl -fsSLO https://raw.githubusercontent.com/PhupChat/phup/main/android/loja/preparar-google.sh
   bash preparar-google.sh
   ```

3. Siga o que ele mostrar no fim: convidar a conta de serviço no Play Console, só para o Phup, com permissão para ver o app, publicar em testes e publicar em produção, e criar as variáveis `PLAY_ACCOUNT` e `PLAY_PROVIDER` no GitHub.

Não há senha guardada: o Google confere que o pedido vem da `main` deste repositório e dá um acesso de poucos minutos. Para desligar, apague `PLAY_PROVIDER`.

## Notificações

### Android

O Firebase só acorda o app. O aviso não leva texto, nome nem conversa: o app busca o envelope cifrado no nosso servidor e o abre no aparelho. O Google sabe que chegou algo e quando.

Uma conversa que não avisa ainda conta em um aviso único, sem som e sem ícone na barra. Ele existe porque o Firebase [passa a atrasar as mensagens](https://firebase.google.com/docs/cloud-messaging/android-message-priority) de um aparelho em que elas não resultam em avisos, e isso atrasaria também as chamadas e os favoritos.

1. No [console do Firebase](https://console.firebase.google.com), crie um projeto e adicione um app Android com o pacote `br.com.kobbo.phup`.
2. Baixe o `google-services.json` e coloque em `android/app/`. Ele identifica o projeto e pode ir para o repositório.
3. Em Configurações do projeto > Contas de serviço, gere uma chave privada. **Ela é secreta**: ponha o conteúdo em base64 na variável `FCM_SERVICE_ACCOUNT` do servidor.

### iPhone

O servidor manda à Apple sempre o mesmo texto, "Nova mensagem". Quem troca esse texto pela mensagem é o próprio aparelho, depois de buscá-la e abri-la. Se o iPhone não acordar o app, como depois de a pessoa o fechar à força, fica o texto genérico. Uma conversa silenciada também toca nesse primeiro aviso, porque o servidor não sabe do silêncio. A Apple sabe que chegou algo e quando.

As chamadas usam um segundo endereço (PushKit), o único que faz um iPhone fechado tocar. Para isso, o aparelho de quem liga marca o envelope da chamada, então o servidor e a Apple sabem que é uma chamada, mas não de quem nem o que se diz. O iPhone toca primeiro com o nome "Phup" e o troca pelo de quem liga ao abrir o envelope.

1. Em [Certificates, Identifiers & Profiles](https://developer.apple.com/account/resources/authkeys/list) > Keys, crie uma chave com o Apple Push Notifications service (APNs) e baixe o arquivo `.p8`. A Apple só deixa baixar uma vez.
2. **Ela é secreta**: ponha o conteúdo em base64 na variável `APNS_KEY` do servidor.
3. Preencha também `APNS_KEY_ID`, os 10 caracteres do nome do arquivo, e `APNS_TEAM_ID`, que aparece em Membership details.

## Etapas

1. App navegável com dados fictícios (pronto)
2. Login e conversa de texto entre duas pessoas, em tempo real (pronto), com criptografia de ponta a ponta
3. Notificações, fotos e áudios (pronto)
4. Grupos e Momentos (pronto)
5. Chamadas de voz e vídeo entre duas pessoas (pronto), depois em grupo
6. Arquivos e localização em tempo real (pronto)
7. Conversas fixadas, listas, contatos do celular e ações ao deslizar uma conversa (pronto)
8. Emojis, stickers e GIFs (pronto; a busca de GIFs precisa da variável `KLIPY_KEY`)
9. Vídeos na conversa, da galeria ou da câmera (pronto)
10. Phup no navegador, ligado ao celular (pronto)
11. Lugares do grupo, com aviso de chegada e saída (pronto; falta a declaração no Play Console)

Os emojis em português vêm do Emojibase (licença MIT). Os stickers são desenhos próprios, gerados por `android/stickers/gerar.py`. As fontes Figtree e Gabarito são distribuídas sob a SIL Open Font License (`android/LICENSE-*.txt`).

A tela Você > Sobre o Phup mostra os códigos abertos que vão no app, com as licenças. A lista é `licencas.json`, feita por `android/licencas/gerar.py`. Mudou uma versão ou pôs uma biblioteca nova? Rode `python3 android/licencas/gerar.py` e mande o resultado: o workflow "Android" recusa uma lista com versões antigas. Uma biblioteca nova do Gradle ou do Xcode precisa antes de uma linha em `PROJETOS`, no próprio arquivo; as do Rust entram sozinhas.

## iPhone

Um código só para os dois celulares, com Compose Multiplatform. Em `android/app/src`:

- `commonMain`: o que é igual nos dois. Não use `java.*`, `android.*` nem `R` aqui; o que muda de um sistema para o outro é um `expect` (veja `ui/Platform.kt` e `media/Pictures.kt`).
- `main`: o que só existe no Android.
- `iosMain`: o que só existe no iPhone. A entrada em Swift e o projeto do Xcode ficam em `ios/`.

Em um Mac com Xcode 26, Rust e Java 17:

```sh
ios/crypto.sh
open ios/Phup.xcodeproj
```

O `Phup.xcodeproj` sai do `ios/project.yml` e fica no repositório, porque o Xcode Cloud precisa achá-lo pronto. Mudou o `project.yml`, ou criou ou apagou um arquivo em `ios/`? Rode `brew install xcodegen && cd ios && xcodegen` e mande o projeto junto. O workflow "iPhone" avisa se ele ficar para trás.

Sem Mac, o workflow "iPhone" compila, sobe um servidor de teste, põe duas contas para conversar no simulador e guarda fotos do app aberto. Se faltar Mac no GitHub, que desiste em 15 minutos, o workflow "Repetir o iPhone sem Mac" tenta de novo sozinho, até 5 vezes. A 2ª e a 4ª tentativas usam um Mac da [Blacksmith](https://app.blacksmith.sh), que é pago por minuto depois da cota gratuita do mês.

### TestFlight

Há dois caminhos, e só um deve ficar ligado.

**Xcode Cloud**, nos Macs da Apple: cada mudança na `main` em `ios/`, `android/` ou `crypto/` vai para o TestFlight, sem esperar o teste do iPhone no GitHub. O `ios/ci_scripts/ci_post_clone.sh` instala lá o Rust e o Java. Para ligar, uma vez só, em um Mac:

1. Abra `ios/Phup.xcodeproj` no Xcode, com a conta da Apple em Settings > Accounts. No Report navigator, aba Cloud, clique em Get Started, escolha o Phup e siga até Edit Workflow.
2. Em Environment, escolha o Xcode 26.3. Em Start Conditions, deixe só Branch Changes da `main`, com Files and Folders começando nas pastas `ios`, `android` e `crypto`. Em Actions, deixe só Archive de iOS, com TestFlight and App Store.
3. Em Grant Access, autorize a Apple só neste repositório, no GitHub.
4. No App Store Connect, em Xcode Cloud > Settings > Build Number, ponha 200 em Next Build Number, para as versões novas ficarem acima das enviadas pelo GitHub.
5. Quando a primeira versão chegar ao TestFlight, crie no GitHub a variável `XCODE_CLOUD` com o valor `1`. Ela desliga o envio pelo GitHub. Para voltar atrás, apague a variável e desative o workflow no Xcode Cloud.

**GitHub**, sem a variável `XCODE_CLOUD`: cada mudança na `main` que passa no teste do iPhone vai para o TestFlight, depois que a chave da Apple estiver no GitHub:

1. No App Store Connect, em Users and Access > Integrations > App Store Connect API, crie uma chave de equipe com o acesso Admin. A Apple exige esse acesso para assinar o app sem um Mac.
2. Em Settings > Secrets and variables > Actions do repositório, crie o segredo `APPSTORE_KEY`, com o conteúdo do arquivo `.p8`, e as variáveis `APPSTORE_KEY_ID`, `APPSTORE_ISSUER_ID` e `APPLE_TEAM_ID`.

A chave dá acesso à conta toda da Apple: não a coloque no repositório nem em conversas.
