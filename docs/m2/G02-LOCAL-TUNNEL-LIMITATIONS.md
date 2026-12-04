# G02 Local Tunnel limitations

Cloudflare Quick Tunnels use randomized temporary hostnames, support up to 200 in-flight requests, and provide no uptime guarantee. The public URL ceases serving when the connector shuts down or the Windows host is unavailable. Free Quick Tunnel mode needs no paid plan or domain purchase. Discover the current verified URL with `tunnel.ps1 -Action Url`. The first usable connector exceeded a 25-second DNS readiness window before a fresh allocation verified within a 75-second window. [Cloudflare Quick Tunnel documentation](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/)

Benchmarks on temporary local infrastructure apply to the Demo. Managed hosting, production provisioning and accepted performance budgets retain their separate gates. Live data, production profiles and managed PostgreSQL are outside this Demo.
