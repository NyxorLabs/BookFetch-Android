# STORAGE-001

Room commits the save stage before the storage operation. A private AtomicFile receipt in noBackupFilesDir records the exact completed output (URI or audio group, total bytes and warning) before the storage call returns. Completion writes Room first, then clears the receipt and partial cache. On startup and host cancellation, the queue restores a valid receipt instead of transferring again.

Death during external publication or before durable receipt creation cannot be atomically reconciled with arbitrary SAF/MediaStore providers. The save stage without a receipt is treated as an unknown outcome, not proof of success or rollback. The record cannot be retried/resumed; the user can inspect the chosen folder and explicitly remove only the record, then enqueue again if appropriate. No external files are deleted or adopted by guessed names. An inaccessible or user-deleted file with a valid receipt remains a normal completed record with the exact reference; the existing saved-file inspection surfaces access problems. No broad storage permission or Room migration.

Ordinary non-interrupted save failures retain the existing best-effort rollback. Historical interrupted records whose save stage was erased by earlier versions cannot be recovered automatically. This change does not guarantee atomic external publication on arbitrary providers or power-loss durability of their data.

The mandatory Android tests reopen a receipt with real Room, cover complete/ambiguous/corrupt receipts, unaffected rows, existing completed rows, retry guards and host cancellation after publication. They simulate interruption rather than killing a physical process. Independent technical audit of the actual storage boundary and failure windows remains appropriate.
