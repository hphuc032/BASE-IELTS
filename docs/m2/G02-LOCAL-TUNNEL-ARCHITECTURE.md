# G02 Local Tunnel architecture

G02-LOCAL-TUNNEL is a temporary synthetic demonstration based on M2.9 `110a922ab896724c9783412bc91ccba59eb5cbd2` and architecture v1.6. The only public hop is Cloudflare Quick Tunnel → Next.js SSR and same-origin BFF on Windows loopback. Next.js signs allowlisted requests to the private Spring Boot listener. Spring Boot uses a dedicated local PostgreSQL 17.12 fixture.

| Boundary | Planned address | Purpose |
| --- | --- | --- |
| Cloudflare → Next.js | `127.0.0.1:3449` | Only Quick Tunnel target |
| Next.js → Spring Boot | `127.0.0.1:18090` | HMAC-signed forwarding, fixed gateway audience |
| Spring Boot → PostgreSQL | `127.0.0.1:55596` | Dedicated Demo database |

The generated external HTTPS origin must be pinned for browser requests. The backend signing audience is `https://base-ielts-demo.local`. An incoming forwarded header never establishes either identity. Only one serving Spring process owns the replay state. Flyway, provisioning, development email and database operations stay local.
