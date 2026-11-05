# Retained v1 compatibility fixture

`retained-v1.daftar` is immutable test data captured on 2026-10-15 from
`daftar_api36` using `RestoreTableLoaderTest`'s explicit `captureV1Fixture=true`
mode. It is a real-schema SQLCipher snapshot exported through `DatabaseBackupSource`
and `ExportCoordinator`, not a schema-agnostic serializer mock.

- Size: 13,324 bytes.
- SHA-256: `9378e3a246fc350891c88c4c5e21a854cc1859772d3c6a8f5b237e2d50dc5bf1`.
- Format v1; Room schema 2; app version label `1.0-v1-fixture`.
- Synthetic public test phrase: `private restore test phrase`.
- Production KDF default: PBKDF2-HMAC-SHA256, 600,000 iterations.
- Two currencies (JOD/USD), movements/reversal/opening balance, four debts with
  different originations/settlements, two checks (including historic assumed
  payment), a linked debt/check, obligation/payment, document/link and five-byte
  attachment. Empty exported tables are retained with their real column shapes.
- Expected recorded balances: JOD 116956 minor units; USD 6877 minor units.

The normal compatibility test reads these bytes, pins their hash, validates the
complete candidate with fresh device-wrapped SQLCipher/attachment keys, and checks
cleanup and unchanged live data. No regeneration is allowed as part of a schema
migration. Keep the original file when adding future format fixtures.

Capture evidence: `D:/BuildCache/logs/daftar/t04-capture-api36.log`, 1/1 passed,
adb exit 0. Cross-device preparation is supplementary; full restore activation,
SAF UI, document opening and OCR have separate acceptance requirements.
