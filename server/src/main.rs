use std::{
    net::SocketAddr,
    time::{Duration, Instant},
};

use anyhow::Context;
use phup_server::{
    App, accounts, admin, age, agents, browsers,
    config::Config,
    didit, files,
    hub::Hub,
    mail::Mailer,
    moments,
    monitor::{self, Monitor},
    panel::Panel,
    positions, push, receipts, router, safety,
    stores::{self, AppStore, PlayStore, Stores},
};
use sqlx::postgres::PgPoolOptions;
use tokio::{net::TcpListener, signal::unix};
use tracing_subscriber::{EnvFilter, layer::SubscriberExt, util::SubscriberInitExt};

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let monitor = Monitor::default();
    tracing_subscriber::registry()
        .with(EnvFilter::try_from_default_env().unwrap_or_else(|_| "info".into()))
        .with(tracing_subscriber::fmt::layer())
        .with(monitor.clone())
        .init();
    // Uma quebra só iria para a saída do processo: assim, aparece também na monitoria.
    std::panic::set_hook(Box::new(|info| tracing::error!("{info}")));
    let config = Config::from_env()?;
    let db = PgPoolOptions::new()
        .max_connections(10)
        .connect(&config.database_url)
        .await
        .context("não foi possível conectar ao PostgreSQL")?;
    sqlx::migrate!().run(&db).await?;
    if let [_, command, username] = &std::env::args().collect::<Vec<_>>()[..] {
        accounts::moderate(&db, command, username).await?;
        println!("feito: {command} {username}");
        return Ok(());
    }

    if config.fcm.is_none() {
        tracing::warn!("sem FCM_SERVICE_ACCOUNT: as notificações do Android estão desligadas");
    }
    if config.apns.is_none() {
        tracing::info!("sem APNS_KEY: as notificações do iPhone estão desligadas");
    }
    let stores = Stores::new(
        config.fcm.as_deref().map(PlayStore::new).transpose()?,
        config.app_store.map(AppStore::new).transpose()?,
    );
    let pusher = push::Pusher::new(
        config
            .fcm
            .map(|account| push::Fcm::new(&account))
            .transpose()?,
        config.apns.map(push::Apns::new).transpose()?,
    );
    if config.agents.mind.is_none() {
        tracing::info!("sem VULTR_INFERENCE_KEY e AGENT_MODEL: os agentes de IA estão desligados");
    }
    if config.turn.is_none() {
        tracing::warn!("sem TURN_SECRET e TURN_HOST: as chamadas estão desligadas");
    }
    let cleaner = db.clone();
    tokio::spawn(async move {
        let mut hourly = tokio::time::interval(Duration::from_secs(60 * 60));
        loop {
            hourly.tick().await;
            if let Err(error) = files::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar arquivos vencidos: {error:?}");
            }
            if let Err(error) = safety::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar denúncias antigas: {error:?}");
            }
            if let Err(error) = admin::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar dados antigos do painel: {error:?}");
            }
            if let Err(error) = monitor::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar a monitoria antiga: {error:?}");
            }
            if let Err(error) = stores::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar avaliações antigas das lojas: {error:?}");
            }
            if let Err(error) = positions::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar posições vencidas: {error:?}");
            }
            if let Err(error) = receipts::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar horários de leitura antigos: {error:?}");
            }
            if let Err(error) = age::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar tentativas de documento: {error:?}");
            }
            if let Err(error) = moments::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar momentos vencidos: {error:?}");
            }
            if let Err(error) = browsers::delete_expired(&cleaner).await {
                tracing::warn!("falha ao desligar navegadores sem uso: {error:?}");
            }
            if let Err(error) = agents::delete_expired(&cleaner).await {
                tracing::warn!("falha ao apagar agentes que saíram: {error:?}");
            }
        }
    });
    let counter = db.clone();
    tokio::spawn(async move {
        let mut often = tokio::time::interval(Duration::from_secs(5 * 60));
        loop {
            often.tick().await;
            if let Err(error) = admin::count_active(&counter).await {
                tracing::warn!("falha ao contar as contas ativas: {error:?}");
            }
        }
    });
    let panel = if config.admins.is_empty() {
        tracing::info!("sem ADMIN_EMAILS: o painel de administração está desligado");
        Panel::default()
    } else {
        Panel::load(&config.admin_dir).context("não foi possível abrir as páginas do painel")?
    };
    // Sem elas, o resto do servidor continua funcionando.
    let site = Panel::load(&config.browser_dir).unwrap_or_else(|error| {
        tracing::warn!("o Phup no navegador está desligado: {error}");
        Panel::default()
    });
    let reviewer = config.review.as_ref().map(|(email, _)| email.as_str());
    age::set_deadlines(&db, config.documents.is_some(), reviewer).await?;
    let app = App {
        admins: config.admins.into(),
        panel: panel.into(),
        site: site.into(),
        started: Instant::now(),
        monitor,
        stores: stores.into(),
        db,
        mailer: Mailer::new(config.mail)?,
        hub: Hub::default(),
        pusher,
        push_grace: Duration::from_secs(5),
        secret: config.secret.into(),
        turn: config.turn,
        review: config.review,
        gifs: config.gifs,
        documents: config
            .documents
            .map(|(url, key)| didit::Reader::new(url, key))
            .transpose()?,
        agents: config.agents,
        trust_proxy: config.trust_proxy,
    };
    // Mesmo desligados, eles recebem as mensagens: sem isso, elas nunca sairiam da fila.
    tokio::spawn(agents::worker::run(app.clone()));
    tokio::spawn(monitor::run(app.clone()));
    // Só o painel mostra as lojas.
    if !app.admins.is_empty() {
        tokio::spawn(stores::run(app.clone()));
    }
    let listener = TcpListener::bind(("0.0.0.0", config.port)).await?;
    tracing::info!("Phup ouvindo na porta {}", config.port);
    let service = router(app).into_make_service_with_connect_info::<SocketAddr>();
    // Encerra sem esperar os WebSockets, que ficam abertos por tempo indefinido.
    tokio::select! {
        result = axum::serve(listener, service) => result?,
        () = shutdown() => tracing::info!("encerrando"),
    }
    Ok(())
}

async fn shutdown() {
    let mut term = unix::signal(unix::SignalKind::terminate()).expect("sinal SIGTERM");
    tokio::select! {
        _ = term.recv() => {}
        _ = tokio::signal::ctrl_c() => {}
    }
}
