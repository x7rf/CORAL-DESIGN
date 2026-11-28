# Reproducible test patches

Canned diagnoses and patches that stand in for Gemini when CORAL runs with `CORAL_REPAIR_MODEL=scripted`
(see the README, "Release scenarios without Gemini"). They let the release path (risk, approval, queue, deployment,
observation, rollback) be checked the same way every time, without the Gemini service.

- Each file answers the requests whose text contains its `match`. Requests also carry the source of every bank class in
  the stack trace, so a match must be text that only its own fault's evidence contains, such as the stack frame
  `at bank.admin.TransferService.fee(`: the first S2 match, `TransferService.fee`, also matched the S3 request through
  `AdminPages.java` and gave S3 the S2 diagnosis, which CORAL rejected (Prompt 09).
- The answers go through exactly the same checks as Gemini's: the diagnosis must cite real source and evidence,
  and the patch must pass the isolated validator.
- Every diagnosis records the model as "scripted test patches (not Gemini)", and Cycle History labels it, so
  scripted cycles are never mistaken for Gemini's work.

| File | Fault | Expected risk |
|---|---|---|
| `s1-statement-month.json` | S1, December statement (`StatementService.periodEnd`) | Low: one file, no money class |
| `s2-transfer-fee.json` | S2 and S5, transfer fee (`TransferService.fee`) | High: TransferService is a money class |
| `s3-top-customers.json` | S3, top-customers report (`ReportService.topCustomers`), Unmatched | High: Unmatched |
