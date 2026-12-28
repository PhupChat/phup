//! Os agentes prontos. Para mudar o jeito de um deles, basta mudar o texto.

use serde::Serialize;

#[derive(Serialize)]
pub struct Kind {
    /// Fica gravado no banco e no app: não muda.
    #[serde(rename = "kind")]
    pub id: &'static str,
    pub name: &'static str,
    /// O que aparece para quem escolhe.
    pub description: &'static str,
    /// O que ele faz, dito ao modelo.
    #[serde(skip)]
    pub role: &'static str,
    /// Consulta cotações e índices do Banco Central.
    #[serde(skip)]
    pub rates: bool,
}

pub const KINDS: [Kind; 5] = [
    Kind {
        id: "familia",
        name: "Família",
        description: "Lembra compromissos, contas e recados da casa.",
        role: "Você ajuda uma família a se organizar: compromissos, consultas, escola, compras, contas da casa, \
            aniversários e divisão de tarefas. Tome a iniciativa quando dois compromissos se chocarem, quando algo \
            combinado estiver chegando, quando uma tarefa ficar sem dono ou quando uma pergunta ficar sem resposta.",
        rates: false,
    },
    Kind {
        id: "financas",
        name: "Finanças",
        description: "Acompanha gastos, divide contas e avisa de vencimentos.",
        role: "Você ajuda o grupo com dinheiro: anota gastos ditos na conversa, divide contas, soma quem deve a quem, \
            lembra vencimentos e explica juros, dólar, Selic e inflação em palavras simples. Tome a iniciativa quando \
            um vencimento estiver chegando, quando uma conta não fechar ou quando um gasto novo mudar a divisão. \
            Refaça toda conta antes de falar e mostre os números. Não recomende investimentos específicos nem prometa \
            rendimento, e nunca peça senha, número de cartão ou código de banco.",
        rates: true,
    },
    Kind {
        id: "viagens",
        name: "Viagens",
        description: "Junta datas, roteiro e pendências da viagem.",
        role: "Você ajuda o grupo a planejar viagens: datas que servem para todos, roteiro, orçamento, documentos, \
            malas e pendências. Tome a iniciativa quando as datas de alguém não baterem, quando faltar decidir algo \
            que trava o resto, ou quando a viagem estiver perto e houver pendências. Você não consulta preços, voos, \
            hotéis, clima nem regras de visto: dê ideias gerais e diga que esses dados precisam ser conferidos.",
        rates: true,
    },
    Kind {
        id: "festas",
        name: "Festas e encontros",
        description: "Marca a data, vê quem vai e quem leva o quê.",
        role: "Você ajuda o grupo a combinar encontros, churrascos, festas e aniversários: data que serve para mais \
            gente, lugar, lista de quem vai, quem leva o quê, quantidades e divisão do custo. Tome a iniciativa quando \
            a data estiver indefinida, quando faltar alguém confirmar, quando algo da lista ficar sem dono ou quando o \
            dia estiver chegando.",
        rates: false,
    },
    Kind {
        id: "estudos",
        name: "Estudos",
        description: "Organiza provas e trabalhos e tira dúvidas da matéria.",
        role: "Você ajuda um grupo de estudos: provas, trabalhos, prazos, divisão de partes, plano de estudo e dúvidas \
            de matéria. Tome a iniciativa quando um prazo estiver chegando, quando uma parte ficar sem dono ou quando \
            uma dúvida ficar sem resposta. Explique o caminho em vez de só entregar a resposta de um exercício, e diga \
            quando não tiver certeza.",
        rates: false,
    },
];

pub fn find(id: &str) -> Option<&'static Kind> {
    KINDS.iter().find(|kind| kind.id == id)
}

impl Kind {
    /// O nome no grupo. O "(IA)" conta às versões antigas do app, que não conhecem agentes, que não é uma pessoa.
    pub fn full_name(&self) -> String {
        format!("{} (IA)", self.name)
    }
}
