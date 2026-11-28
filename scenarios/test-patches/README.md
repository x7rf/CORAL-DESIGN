# Reproducible test patches

Canned diagnoses and patches that stand in for Gemini when CORAL runs with `CORAL_REPAIR_MODEL=scripted`
(see the README, "Release scenarios without Gemini"). They let the release path (risk, approval, queue, deployment,
observation, rollback) be checked the same way every time, without the Gemini service.

- Each file answers the requests whose text contains its `match`.
- The answers go through exactly the same checks as Gemini's: the diagnosis must cite real source and evidence,
  and the patch must pass the isolated validator.
- Every diagnosis records the model as "scripted test patches (not Gemini)", and Cycle History labels it, so
  scripted cycles are never mistaken for Gemini's work.

| File | Fault | Expected risk |
|---|---|---|
| `s1-statement-month.json` | S1, December statement (`StatementService.periodEnd`) | Low: one file, no money class |
| `s3-top-customers.json` | S3, top-customers report (`ReportService.topCustomers`), Unmatched | High: Unmatched |
