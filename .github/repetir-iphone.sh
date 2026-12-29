#!/bin/bash
# Repete uma execução do iPhone enquanto ela cair por falta de Mac, até 5 vezes.
# Não repete um teste que falhou, nem uma execução que já tem outra mais nova no lugar.
# Para só conferir, sem repetir nada: SIMULAR=1 GITHUB_REPOSITORY=dono/repo RUN_ID=123 .github/repetir-iphone.sh
set -euo pipefail
repo="repos/$GITHUB_REPOSITORY"
max=5

faltou_mac() {
  local job
  for job in $(gh api "$repo/actions/runs/$RUN_ID/jobs?per_page=100" --jq '.jobs[] | select(.conclusion == "cancelled" and (.steps | length) == 0) | .id'); do
    if gh api "$repo/check-runs/$job/annotations" --jq '.[].message' | grep -q 'not acquired by Runner'; then return 0; fi
  done
  return 1
}

# Uma execução mais nova já cobre esta, e a de um PR fechado não serve mais.
ficou_velha() {
  local novas abertos
  if [ "$event" = pull_request ]; then
    abertos=$(gh api --method GET "$repo/pulls" -f state=open -f head="$owner:$branch" --jq length)
    if [ "$abertos" -eq 0 ]; then return 0; fi
  fi
  novas=$(gh api --method GET "$repo/actions/workflows/$workflow/runs" -f branch="$branch" -f event="$event" -f per_page=20 \
    --jq "[.workflow_runs[] | select(.run_number > $number)] | length")
  [ "$novas" -gt 0 ]
}

IFS=$'\t' read -r workflow branch owner event number < <(gh api "$repo/actions/runs/$RUN_ID" --jq '[.workflow_id, .head_branch, .head_repository.owner.login, .event, .run_number] | @tsv')

while true; do
  IFS=$'\t' read -r status conclusion attempt < <(gh api "$repo/actions/runs/$RUN_ID" --jq '[.status, .conclusion // "nenhuma", .run_attempt] | @tsv')
  if [ "$status" != completed ]; then
    sleep 120
    continue
  fi
  if [ "$conclusion" = success ]; then echo "Passou na tentativa $attempt."; exit 0; fi
  if ! faltou_mac; then echo "Não foi falta de Mac: nada a repetir."; exit 0; fi
  if ficou_velha; then echo "O PR foi fechado ou já há uma execução mais nova de $branch."; exit 0; fi
  if [ "$attempt" -gt "$max" ]; then echo "::error::Sem Mac livre em $attempt tentativas. Repita mais tarde."; exit 1; fi
  if [ -n "${SIMULAR:-}" ]; then echo "Repetiria a tentativa $attempt de $branch."; exit 0; fi

  # As tentativas pares usam os Macs da Blacksmith (veja o ios.yml) e não esperam. As outras voltam ao GitHub e dão um tempo.
  espera=$(( attempt % 2 ? 0 : attempt * 5 ))
  echo "Sem Mac na tentativa $attempt. Nova tentativa em $espera minutos."
  sleep $((espera * 60))
  if ficou_velha; then echo "O PR foi fechado ou já há uma execução mais nova de $branch."; exit 0; fi
  # Alguém pode ter repetido à mão durante a espera.
  if [ "$(gh api "$repo/actions/runs/$RUN_ID" --jq .run_attempt)" = "$attempt" ]; then
    gh api -X POST "$repo/actions/runs/$RUN_ID/rerun-failed-jobs" > /dev/null
  fi
  sleep 60
done
