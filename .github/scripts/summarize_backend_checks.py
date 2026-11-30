import argparse
from pathlib import Path
from xml.etree import ElementTree


MATCHMAKING_TESTS = "com.buddyup.api.matchmaking.internal"
REFERENCE_TESTS = (
    (
        "Expiração no instante limite (unitário)",
        f"{MATCHMAKING_TESTS}.SpotPublicationExpiryTest",
        "shouldExpireOpenPublicationWhenClockReachesDeadline",
    ),
    (
        "Renovação de sessão por atividade (PostgreSQL)",
        "com.buddyup.api.accounts.internal.AccountRecoveryTest",
        "shouldRenewSessionDeadlineWhenNativeSessionIsUsedBeforeExpiring",
    ),
    (
        "Publicação concorrente (PostgreSQL)",
        f"{MATCHMAKING_TESTS}.SpotPublicationHttpTest",
        "shouldPersistExactlyOnePublicationWhenSameOwnerPublishesConcurrently",
    ),
    (
        "Atualização da migração V6 para V7 (PostgreSQL)",
        f"{MATCHMAKING_TESTS}.SpotPublicationMigrationTest",
        "shouldPreserveExistingAccountAndModeDataWhenUpgradingFromVersionSix",
    ),
)
OUTCOMES = {
    "success": "Passou",
    "failure": "Falhou",
    "skipped": "Não executado",
    "cancelled": "Cancelado",
}


def test_outcomes(report_dir):
    outcomes = {}
    for report in sorted(report_dir.glob("TEST-*.xml")):
        for case in ElementTree.parse(report).getroot().findall("testcase"):
            if case.find("failure") is not None or case.find("error") is not None:
                outcome = "failure"
            elif case.find("skipped") is not None:
                outcome = "skipped"
            else:
                outcome = "success"
            outcomes[case.get("classname"), case.get("name")] = outcome
    return outcomes


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--reports", type=Path, required=True)
    parser.add_argument("--openapi", choices=OUTCOMES, required=True)
    parser.add_argument("--maven", choices=OUTCOMES, required=True)
    args = parser.parse_args()

    outcomes = test_outcomes(args.reports)
    checks = [
        (scenario, f"`{class_name.rsplit('.', 1)[-1]}#{method}`", outcomes.get((class_name, method), "skipped"))
        for scenario, class_name, method in REFERENCE_TESTS
    ]
    checks.extend((
        ("Contrato OpenAPI", "Lint, tipos gerados, mock e compatibilidade", args.openapi),
        ("Suíte completa e empacotamento", "`mvnw verify`", args.maven),
    ))

    print("## Evidências do backend\n")
    print("| Cenário | Verificação | Resultado |")
    print("| --- | --- | --- |")
    for scenario, verification, status in checks:
        print(f"| {scenario} | {verification} | {OUTCOMES[status]} |")

    return int(any(status != "success" for _, _, status in checks))


if __name__ == "__main__":
    raise SystemExit(main())
