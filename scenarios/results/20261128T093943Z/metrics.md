| Metric | Result | Sample and boundaries |
|---|---|---|
| Detection rate | 16/16 (100 %) | One fault triggered per scenario run (S4: one injected log line). Detection time, first log entry to Detected: median 0.489 s, max 0.892 s (n = 16) |
| Localization accuracy | 16/16 (100 %) | Cycles with a root cause; class and method compared with scenarios/ground-truth.csv. Model: scripted test patches (not Gemini) |
| Patch success rate | 14/14 (100 %) | Cycles whose baseline passed; a patch is accepted when a candidate passed validation |
| Regression rate | 6/12 (50 %) of deployments rolled back | 6 rollbacks were induced on purpose (S6, S7, S7b); without them 0/6 (0 %) |
| Recovery time | median 175.6 s (min 165.5, max 190.2) | First log entry to Healed, n = 6; includes the 2 min observation and, for S2 and S3, the runner's immediate approval |
| Rollback success rate | 4/6 (67 %) | Verified rollbacks of all rollbacks; every rollback here was induced, and S7b's restore was made to fail on purpose |

Scenario outcomes as expected: 16/16. Unresolved cycles: #2, #5, #10, #13.
Peak memory (docker stats, every 2 s): 1267.0 MiB for the whole stack; 1267.0 MiB while a validator ran. By container: bank 177.4, bank-db 54.8, coral 600.8, mailpit 7.7, validator 492.8.

Records: 102 status changes, illegal transitions 0 , unknown actors 0; 16 changes into Awaiting Approval, Unresolved or Rolled Back, 16 Mailpit messages and 16 sent notification rows; 16/16 cycles on the Repair Cycles page; append-only refusals 5/5 (on a copy of the database).

| Run | Scenario | Cycle | Type | Risk | Root cause | Baseline | Patch requests | Decision | Deploys | Rollbacks (verified) | Final | Detection s | Recovery s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | S1 | #1 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 0 (0) | HEALED | 0.516 | 165.5 |
| 1 | S4 | #2 | STATEMENT_MONTH_ROLLOVER |  | bank.admin.StatementService.periodEnd | failed | 0 |  | 0 | 0 (0) | UNRESOLVED | 0.601 |  |
| 1 | S2 | #3 | TRANSFER_FEE_DIVISION | HIGH | bank.admin.TransferService.fee | passed | 1 | APPROVED by ops.check | 1 | 0 (0) | HEALED | 0.36 | 175.2 |
| 1 | S3 | #4 | UNMATCHED | HIGH | bank.admin.ReportService.topCustomers | passed | 1 | APPROVED by ops.check | 1 | 0 (0) | HEALED | 0.339 | 181.2 |
| 1 | S5 | #5 | TRANSFER_FEE_DIVISION | HIGH | bank.admin.TransferService.fee | passed | 1 | REJECTED by ops.check | 0 | 0 (0) | UNRESOLVED | 0.563 |  |
| 1 | S6 | #6 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 1 (1) | ROLLED_BACK | 0.335 |  |
| 1 | S7 | #7 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 1 (1) | ROLLED_BACK | 0.796 |  |
| 1 | S7b | #8 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 1 (0) | ROLLED_BACK | 0.892 |  |
| 2 | S1 | #9 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 0 (0) | HEALED | 0.185 | 165.6 |
| 2 | S4 | #10 | STATEMENT_MONTH_ROLLOVER |  | bank.admin.StatementService.periodEnd | failed | 0 |  | 0 | 0 (0) | UNRESOLVED | 0.531 |  |
| 2 | S2 | #11 | TRANSFER_FEE_DIVISION | HIGH | bank.admin.TransferService.fee | passed | 1 | APPROVED by ops.check | 1 | 0 (0) | HEALED | 0.262 | 176.0 |
| 2 | S3 | #12 | UNMATCHED | HIGH | bank.admin.ReportService.topCustomers | passed | 1 | APPROVED by ops.check | 1 | 0 (0) | HEALED | 0.461 | 190.2 |
| 2 | S5 | #13 | TRANSFER_FEE_DIVISION | HIGH | bank.admin.TransferService.fee | passed | 1 | REJECTED by ops.check | 0 | 0 (0) | UNRESOLVED | 0.265 |  |
| 2 | S6 | #14 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 1 (1) | ROLLED_BACK | 0.051 |  |
| 2 | S7 | #15 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 1 (1) | ROLLED_BACK | 0.701 |  |
| 2 | S7b | #16 | STATEMENT_MONTH_ROLLOVER | LOW | bank.admin.StatementService.periodEnd | passed | 1 |  | 1 | 1 (0) | ROLLED_BACK | 0.709 |  |
