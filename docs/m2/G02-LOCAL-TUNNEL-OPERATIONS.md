# G02 Local Tunnel operations

Start in order: dedicated PostgreSQL fixture, signed Spring Boot Demo, loopback Next.js, then Quick Tunnel. Stop the tunnel first and check `Status`. Stop only the managed Next.js and Spring processes and the dedicated database cluster. Before restarting Spring, close external ingress and maintain a single serving process through the replay window.

Store backups outside Git. Restore creates a distinct nonserving target. Compare the accepted schema, data and ACL evidence before routing any application to a restored database. Reset is an explicit operator action against the attested Demo identity and requires confirmation. The acceptance run used clean fixtures and did not invoke reset on existing data. Startup never resets a fixture automatically.

With the tunnel stopped, use `local-demo.ps1 -Action Backup -StateDirectory $state -BackupFile <external-new-dump>` and `-Action Restore -StateDirectory $state -BackupFile <external-existing-dump>`. For reset, first obtain the exact dedicated database name using `-Action Status`, then pass it as `-ConfirmReset` to `-Action Reset`. Reset retires the owned fixture and permits a fresh start. Existing database files are retained.

If tunnel health fails, stop the owned process and retest the local frontend marker and signed backend before creating another temporary hostname. Runtime state is in `tools/demo/runtime/` and is ignored. Find the latest actual hostname with `-Action Url`.
