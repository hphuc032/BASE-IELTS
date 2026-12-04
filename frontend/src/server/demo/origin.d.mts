export function localOrigin(value: string | undefined): string | null;
export function demoEnabled(env?: NodeJS.ProcessEnv): boolean;
export function demoBrowserContext(host: string | null, env?: NodeJS.ProcessEnv): { origin: string; allowAccountProvisioning: boolean } | null;
export function demoBrowserOrigin(host: string | null, env?: NodeJS.ProcessEnv): string | null;
export function demoTransport(env?: NodeJS.ProcessEnv): { upstreamOrigin: string; audience: string; keyId?: string; keyHex?: string } | null;
