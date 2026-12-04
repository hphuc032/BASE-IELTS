# G02 Local Tunnel implementation

The integration checkout is `codex/g02-local-tunnel-demo` at the accepted M2.9 parent `110a922ab896724c9783412bc91ccba59eb5cbd2`. The earlier G02 Demo checkout remains separate. All 16 earlier local paths matched their recorded SHA-256 values before this implementation.

The Windows inventory recorded build `10.0.26300`, Java 21, Maven Wrapper distribution 3.9.11, Node 24.14.0, npm 11.9.0, Edge 158.0.4370.45, Narrator installed, WSL Ubuntu running and Docker Engine 29.4.3. WSL and the Docker API require the Windows user context in this environment. The proposed Demo ports 3449, 18090 and 55596 had no listeners in the A0 inventory.

The Quick Tunnel launcher pins the Cloudflare release SHA-256, verifies the local listener and readiness marker, accepts a generated HTTPS origin from cloudflared, pins it in the ignored runtime directory, and checks anonymous Student access and readiness concealment over HTTPS. Its stop action clears the origin and checks child identity before stopping the recorded process.

Spring Boot 4.1.3 runs with a Demo-only entry point on the test classpath, which keeps the delivery artifact and production profile unchanged. Flyway runs separately via the accepted migration owner. The Demo uses existing identity and content services and the unchanged Public Projection adapter. The launch supervisor generates a new local signing key and waits for the signed projector after the replay quarantine. The Demo BFF keeps account provisioning closed whenever an origin pin is present, including requests with the loopback Host label. The default frontend build preserves the accepted API rewrite and hides Student, Staff and Demo-only routes.

The Windows workspace evidence file `tools/demo/runtime/reviewed-implementation.sha256` records raw SHA-256 hashes for all 34 reviewed source, automation and test paths. The evidence file SHA-256 is `77710454b5bbc6e9483f85a8970d52265e2aab967002582c2fa7955548738f20`. The runtime directory is ignored and holds process identifiers, ephemeral origin pins and local evidence.

The launcher supplies `BASE_G02_LOCAL_TUNNEL`, `BASE_G02_FRONTEND_ORIGIN`, `BASE_G02_TUNNEL_ORIGIN_FILE`, `BASE_BACKEND_ORIGIN`, `BASE_STAFF_UI_FIXTURE`, and `BASE_STUDENT_UI_FIXTURE` only to the Demo frontend. It generates `BASE_GATEWAY_KEY_HEX` for the local process pair. The PostgreSQL binary comes from the attested PostgreSQL 17.12 WSL runtime prefix. Set `JAVA_HOME` to JDK 21 before launching. The Demo database and backend log files are under the owned Windows temporary state or corresponding WSL fixture directories.

See [acceptance evidence](G02-LOCAL-TUNNEL-ACCEPTANCE.md) for executed controls and open gates.
