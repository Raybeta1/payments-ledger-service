"""Exercise the smoke script against fixture responses without Docker or networking."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest


SMOKE = Path(__file__).resolve().parents[1] / "ledger-smoke.sh"
CURL_FIXTURE = """#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
from urllib.parse import urlsplit

args = sys.argv[1:]
assert args[0] == "-q"  # Ignore ~/.curlrc before interpreting other options.
assert args[args.index("--noproxy") + 1] == "*"
url = urlsplit(next(arg for arg in args if arg.startswith("http:")))
assert url.netloc == "127.0.0.1:8080"
path = url.path
scenario = os.environ["SMOKE_SCENARIO"]
state = Path(os.environ["SMOKE_STATE"])
with (state / "requests").open("a") as requests:
    print(path, file=requests)

def next_index(name):
    counter = state / name
    count = int(counter.read_text()) + 1 if counter.exists() else 1
    counter.write_text(str(count))
    return count

if path == "/actuator/health":
    attempt = next_index("health")
    down = scenario == "unready" or (scenario == "slow-start" and attempt < 3)
    result = {"status": "DOWN" if down else "UP"}
elif path == "/auth/token":
    result = {"token": [] if scenario == "bad-token" else "fixture-token"}
elif path == "/api/accounts":
    index = next_index("accounts")
    account_id = ["from", "to"][index - 1]
    if index == 2 and scenario == "duplicate-account":
        account_id = "from"
    if index == 1 and scenario == "invalid-account":
        account_id = []
    result = {"id": account_id}
elif path == "/api/accounts/from/deposits":
    result = {"id": "deposit"}
elif path == "/api/transfers":
    attempt = next_index("transfers")
    assert "Idempotency-Key: demo-transfer-from" in args
    assert json.loads(args[args.index("--data") + 1]) == {
        "fromAccountId": "from", "toAccountId": "to", "amount": 250, "currency": "USD"
    }
    replayed = attempt == 2 and scenario != "no-replay"
    Path(args[args.index("-D") + 1]).write_bytes(
        ("HTTP/1.1 201 Created\\r\\nidempotent-replayed: " + str(replayed).lower() + "\\r\\n\\r\\n").encode()
    )
    transfer_id = "transfer"
    if attempt == 2 and scenario == "different-transfer":
        transfer_id = "another-transfer"
    if attempt == 1 and scenario == "invalid-transfer":
        transfer_id = None
    result = {"id": transfer_id}
elif path in ("/api/accounts/from", "/api/accounts/to"):
    result = {"balance": (749 if scenario == "bad-balance" else 750)
                         if path.endswith("/from") else 250}
elif path in ("/api/accounts/from/entries", "/api/accounts/to/entries"):
    assert url.query == "limit=1"
    result = [{"transferId": "transfer", "amount": 249 if scenario == "bad-entry" else 250,
               "direction": "DEBIT" if "/from/" in path else "CREDIT"}]
elif path == "/api/transfers/transfer":
    attempt = next_index("settlement")
    status = "SETTLED" if attempt > 1 else "POSTED"
    if scenario == "settlement-stuck":
        status = "POSTED"
    if scenario == "settlement-failed":
        status = "SETTLEMENT_FAILED"
    result = {"id": "transfer", "status": status}
elif path == "/api/admin/ledger/verify":
    result = {"consistent": scenario != "bad-audit"}
elif path == "/api/admin/ledger/outbox":
    result = {"recordsConsistent": scenario != "bad-outbox-audit",
              "pending": 1 if scenario != "empty-outbox-audit" else 0,
              "published": 1 if scenario != "empty-outbox-audit" else 0,
              "payloadMismatches": 1 if scenario == "corrupt-outbox-payload" else 0}
    if scenario == "missing-outbox-payload-count":
        del result["payloadMismatches"]
elif path == "/api/admin/ledger/idempotency":
    result = {"storageConsistent": scenario != "bad-receipt-audit",
              "total": 2, "incomplete": 0, "digestMismatches": 0, "invalidReceipts": 0,
              "legacyReadable": 0, "verifiedDigests": 2}
    if scenario == "receipt-digest-mismatch":
        result["digestMismatches"] = 1
    if scenario == "missing-receipt-count":
        del result["verifiedDigests"]
    if scenario == "incorrect-receipt-total":
        result["total"] = 3
elif path == "/api/admin/ledger/settlements":
    result = {"recordsConsistent": scenario != "bad-settlement-audit",
              "settled": 0 if scenario == "empty-settlement-audit" else 1,
              "pendingWithProcessedMarkers": 1 if scenario == "pending-processed-marker" else 0}
    if scenario == "missing-processed-marker-count":
        del result["pendingWithProcessedMarkers"]
else:
    raise AssertionError(path)
print(json.dumps(result))
"""


class LedgerSmokeTest(unittest.TestCase):
    def run_smoke(self, scenario, *options):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            curl = base / "curl"
            curl.write_text(CURL_FIXTURE)
            curl.chmod(0o700)
            sleep = base / "sleep"
            sleep.write_text("#!/bin/sh\nexit 0\n")
            sleep.chmod(0o700)
            env = dict(os.environ, PATH=f"{base}:{os.environ['PATH']}",
                       SMOKE_SCENARIO=scenario, SMOKE_STATE=directory)
            # The stub launches a Python process per request. A slow CI runner
            # can take more than 15 seconds for the 30-attempt polling fixture.
            # Keep the harness bounded; the test asserts the exact retry count.
            result = subprocess.run(["bash", str(SMOKE), *options], env=env, text=True,
                                    capture_output=True, timeout=45)
            return result, (base / "requests").read_text().splitlines()

    def test_healthy_replay_and_postings(self):
        result, requests = self.run_smoke("healthy")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Ledger smoke passed", result.stdout)
        self.assertEqual(requests.count("/api/transfers"), 2)
        self.assertNotIn("/api/transfers/transfer", requests)

    def test_unready_service_prevents_writes(self):
        result, requests = self.run_smoke("unready")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Ledger not ready", result.stderr)
        self.assertEqual(requests, ["/actuator/health"])

    def test_waits_until_ready_before_writing(self):
        result, requests = self.run_smoke("slow-start", "--wait-ready")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(requests[:4], ["/actuator/health"] * 3 + ["/auth/token"])

    def test_readiness_wait_is_bounded_and_does_not_write(self):
        result, requests = self.run_smoke("unready", "--wait-ready")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Ledger not ready", result.stderr)
        self.assertEqual(requests, ["/actuator/health"] * 30)

    def test_malformed_token_stops_before_creating_accounts(self):
        result, requests = self.run_smoke("bad-token")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("did not return usable tokens", result.stderr)
        self.assertEqual(requests, ["/actuator/health", "/auth/token"])

    def test_invalid_account_id_stops_before_deposit(self):
        result, requests = self.run_smoke("invalid-account")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("did not return a usable account ID", result.stderr)
        self.assertNotIn("/api/accounts/from/deposits", requests)

    def test_same_account_id_twice_stops_before_deposit(self):
        result, requests = self.run_smoke("duplicate-account")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("returned the same ID twice", result.stderr)
        self.assertNotIn("/api/accounts/from/deposits", requests)

    def test_missing_replay_fails_before_reporting_success(self):
        result, _ = self.run_smoke("no-replay")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Expected Idempotent-Replayed: true", result.stderr)

    def test_bad_initial_transfer_id_does_not_send_retry(self):
        result, requests = self.run_smoke("invalid-transfer")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("First transfer did not return a usable transfer ID", result.stderr)
        self.assertEqual(requests.count("/api/transfers"), 1)

    def test_replay_with_different_transfer_id_is_rejected(self):
        result, requests = self.run_smoke("different-transfer")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Retry returned a different transfer ID", result.stderr)
        self.assertNotIn("/api/accounts/from", requests)

    def test_balance_mismatch_reports_account_and_expected_units(self):
        result, requests = self.run_smoke("bad-balance")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Balance check failed for account from (expected 750 minor units)", result.stderr)
        self.assertNotIn("/api/accounts/from/entries", requests)

    def test_wrong_entry_amount_fails_before_audit(self):
        result, requests = self.run_smoke("bad-entry")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("DEBIT posting check failed for account from", result.stderr)
        self.assertIn("/api/accounts/from/entries", requests)
        self.assertNotIn("/api/admin/ledger/verify", requests)

    def test_outbox_audit_prevents_false_success_before_waiting_for_settlement(self):
        for scenario in ("bad-outbox-audit", "empty-outbox-audit", "corrupt-outbox-payload", "missing-outbox-payload-count"):
            with self.subTest(scenario=scenario):
                result, requests = self.run_smoke(scenario, "--wait-settlement")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Outbox record audit failed", result.stderr)
                self.assertNotIn("/api/transfers/transfer", requests)
                self.assertNotIn("Ledger smoke passed", result.stdout)

    def test_receipt_audit_requires_verified_digests_and_coherent_counts(self):
        for scenario in ("bad-receipt-audit", "receipt-digest-mismatch",
                         "missing-receipt-count", "incorrect-receipt-total"):
            with self.subTest(scenario=scenario):
                result, requests = self.run_smoke(scenario, "--wait-settlement")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Idempotency receipt audit failed", result.stderr)
                self.assertNotIn("/api/transfers/transfer", requests)
                self.assertNotIn("Ledger smoke passed", result.stdout)

    def test_settlement_wait_polls_the_original_transfer(self):
        result, requests = self.run_smoke("healthy", "--wait-settlement")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Transfer transfer settled", result.stdout)
        self.assertEqual(requests.count("/api/transfers"), 2)
        self.assertEqual(requests.count("/api/transfers/transfer"), 2)
        self.assertEqual(requests[-1], "/api/admin/ledger/settlements")

    def test_settlement_record_audit_disagrees_after_status_success(self):
        for scenario in ("bad-settlement-audit", "empty-settlement-audit",
                         "pending-processed-marker", "missing-processed-marker-count"):
            with self.subTest(scenario=scenario):
                result, requests = self.run_smoke(scenario, "--wait-settlement")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Settlement record audit failed", result.stderr)
                self.assertEqual(requests.count("/api/transfers"), 2)
                self.assertNotIn("Ledger smoke passed", result.stdout)

    def test_failed_settlement_stops_immediately(self):
        result, requests = self.run_smoke("settlement-failed", "--wait-settlement")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Settlement failed for transfer", result.stderr)
        self.assertEqual(requests.count("/api/transfers/transfer"), 1)

    def test_settlement_poll_is_bounded(self):
        result, requests = self.run_smoke("settlement-stuck", "--wait-settlement")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Timed out waiting for settlement", result.stderr)
        self.assertEqual(requests.count("/api/transfers/transfer"), 30)

    def test_inconsistent_audit_fails(self):
        result, requests = self.run_smoke("bad-audit")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Ledger audit failed", result.stderr)
        self.assertIn("/api/admin/ledger/verify", requests)
        self.assertNotIn("Ledger smoke passed", result.stdout)


if __name__ == "__main__":
    unittest.main()
