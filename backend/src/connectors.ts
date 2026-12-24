import { GitHubLogin } from "./github-login.js";
import { join } from "node:path";
import { randomUUID, randomBytes } from "node:crypto";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { auth, type OAuthClientProvider } from "@modelcontextprotocol/sdk/client/auth.js";
import type { AgentTool } from "@earendil-works/pi-agent-core";
import type { Store } from "./storage.js";
import { X_API_TOOLS, callXApiTool } from "./x-api.js";

export type Connector = { id: string; name: string; transport: "http" | "stdio" | "rest" | "x-api"; url: string;
  command: string; args: string[]; token: string; enabled: boolean; marketplaceId?: string; notes?: string; env?: Record<string,string>; headers?: Record<string,string>; oauth?: boolean; oauthData?: { tokens?: any; client?: any; verifier?: string }; };

/** Private MCP configurations; official SDK transports run on the phone's Node runtime. */
export class Connectors {
  private records = new Map<string, Connector>();
  private clients = new Map<string, Promise<Client>>();
  private pending = new Map<string, { id: string; expires: number; url?: string }>();
  private github: GitHubLogin;
  constructor(private store: Store, private oauthRedirect = "http://127.0.0.1:8787/api/oauth/mcp/callback") {
    this.github=new GitHubLogin(join(store.dir,"github-cli"),async(id,token)=>{const c=this.records.get(id);if(!c||!this.githubTarget(c)||!c.enabled||!c.oauth)throw Error("GitHub connection changed during sign-in");c.token=token;c.oauthData={tokens:{access_token:token,token_type:"Bearer"}};await this.persist();});
  }
  /** The Google OAuth client from the Workspace connection, so the Gmail check reuses it. */
  googleOAuth(){const c=[...this.records.values()].find(item=>item.marketplaceId==="google-workspace"&&item.enabled);const clientId=c?.env?.GOOGLE_OAUTH_CLIENT_ID,clientSecret=c?.env?.GOOGLE_OAUTH_CLIENT_SECRET;return clientId&&clientSecret?{clientId,clientSecret}:null;}
  private githubTarget(c:Connector){return c.marketplaceId==="github"&&c.transport==="http"&&c.url==="https://api.githubcopilot.com/mcp/";}
  githubStatus(id:string){this.require([id]);const c=this.records.get(id)!;if(!this.githubTarget(c))throw Error("This connection does not use GitHub device sign-in");return this.github.status(id);}
  cancelGitHub(id:string){this.require([id]);this.github.cancel(id);return {status:"cancelled"};}
  async init() { for (const c of await this.store.read<Connector[]>("connectors", [])) this.records.set(c.id, c); await this.github.initCliPath(); }
  private githubAccount(){const c=[...this.records.values()].find(c=>this.githubTarget(c)&&c.enabled&&!!c.token);if(!c)throw Error('Add GitHub and finish signing in through Marketplace first.');return c;}
  async prepareGitHubCli(){const c=this.githubAccount();await this.github.ensureCli(c.token);return {ready:true,command:'gh',note:'Restart existing terminals to refresh their environment. GitHub authorization is shared across bot workspaces.'};}
  async githubCommand(args:string[],signal?:AbortSignal){const c=this.githubAccount();const result=await this.github.command(c.token,args,signal);return {...result,stdout:this.redact(result.stdout),stderr:this.redact(result.stderr)};}
  private argumentSecrets(c:Connector){return c.args.flatMap((arg,i)=>{if(i>0&&/^--?[\w-]*(?:token|secret|password|api[-_]?key)$/i.test(c.args[i-1]))return [arg];const inline=arg.match(/^--?[\w-]*(?:token|secret|password|api[-_]?key)=(.+)$/i);return inline?[inline[1]]:[];});}
  list() { return [...this.records.values()].map(({ token, env, headers, oauthData, ...c }) => ({ ...c,args:c.args.map(arg=>this.redact(arg)), hasToken: !!token, envKeys: Object.keys(env || {}), headerKeys: Object.keys(headers || {}), authStatus: c.oauth ? oauthData?.tokens ? "authorized" : "sign_in_required" : "configured" })); }
  redact(text: string) { for (const c of this.records.values()) for (const secret of [c.token, ...this.argumentSecrets(c), ...Object.values(c.env || {}), ...Object.values(c.headers || {}), c.oauthData?.tokens?.access_token, c.oauthData?.tokens?.refresh_token, c.oauthData?.client?.client_secret, c.oauthData?.verifier]) if (typeof secret === "string" && secret) text = text.split(secret).join("[redacted]"); return text; }
  require(ids: string[]) { for (const id of ids) { const c = this.records.get(id); if (!c?.enabled) throw Error("A selected MCP connection is missing or disabled"); } }
  async save(input: any) {
    const previous = input.id ? this.records.get(input.id) : undefined;
    if (input.id && !previous) throw Error("Connection not found");
    if (!previous && this.records.size >= 64) throw Error("Connection limit reached");
    if (typeof input.name !== "string" || !input.name.trim() || input.name.length > 80) throw Error("Enter a connection name (1–80 characters)");
    if (!["http", "stdio", "rest", "x-api"].includes(input.transport)) throw Error("Choose HTTP, stdio, REST API, or X API transport");
    const sameTarget = !previous || previous.transport === input.transport && (input.transport === "http" || input.transport === "rest" ? previous.url === input.url : input.transport === "x-api" ? true : previous.command === input.command);
    const notes = input.notes === undefined ? (previous?.notes || "") : String(input.notes).trim().slice(0, 2000);
    const c: Connector = { id: previous?.id || randomUUID(), name: input.name.trim(), transport: input.transport,
      url: input.url || "", command: input.command || "", args: input.args || [],
      token: input.clearToken ? "" : input.token || (sameTarget ? previous?.token : "") || "", enabled: input.enabled !== false, marketplaceId: input.marketplaceId ?? previous?.marketplaceId, notes, env: this.secretMap(input.env, sameTarget ? previous?.env : undefined, false, input.preserveSecrets === true), headers: this.secretMap(input.headers, sameTarget ? previous?.headers : undefined, true, input.preserveSecrets === true), oauth: input.oauth === undefined ? previous?.oauth : input.oauth === true, oauthData: previous?.url === input.url ? previous?.oauthData : undefined };
    if (c.marketplaceId !== undefined && (typeof c.marketplaceId !== "string" || !/^[a-z0-9-]{1,60}$/.test(c.marketplaceId))) throw Error("Invalid marketplace identity");
    if (typeof c.token !== "string" || c.token.length > 8000 || /[\r\n]/.test(c.token)) throw Error("Invalid bearer token");
    if (c.transport === "http" || c.transport === "rest") {
      const url = new URL(c.url);
      if (url.username || url.password || [...url.searchParams.keys()].some(key=>/token|secret|password|api[_-]?key|authorization/i.test(key)) || url.hash || (url.protocol !== "https:" && !(url.protocol === "http:" && ["127.0.0.1", "localhost", "[::1]"].includes(url.hostname)))) throw Error("Use HTTPS, or loopback HTTP, without URL credentials, secret query parameters or fragments");
    } else if (c.transport === "x-api") {
      c.url = "https://api.x.com/2";
      c.oauth = false;
    } else if (typeof c.command !== "string" || !c.command.trim() || c.command.length > 500 || !Array.isArray(c.args) || c.args.length > 40 || c.args.some(a => typeof a !== "string" || a.length > 2000)) throw Error("Enter an executable and JSON array of arguments");
    for (const [state, pending] of this.pending) if (pending.id === c.id) this.pending.delete(state);
    this.github.cancel(c.id); await this.disconnect(c.id); this.records.set(c.id, c); await this.persist(); return this.list().find(item => item.id === c.id)!;
  }
  private secretMap(input: unknown, previous?: Record<string,string>, headers=false, merge=false) {
    if(input === undefined) return previous || {};
    if(!input || typeof input !== "object" || Array.isArray(input) || Object.keys(input).length>32) throw Error("Use an object of at most 32 secret values");
    const result: Record<string,string>=merge?{...previous}:{};
    for(const [name,value] of Object.entries(input)) {
      if(!(headers ? /^[A-Za-z][A-Za-z0-9-]{0,79}$/ : /^[A-Za-z_][A-Za-z0-9_]{0,79}$/).test(name) || typeof value!=="string" || value.length>8000 || /[\r\n\0]/.test(value) || headers && /^(host|content-length|connection|cookie)$/i.test(name)) throw Error("Invalid secret variable or header");
      result[name]=value;
    } if(Object.keys(result).length>32)throw Error("Use at most 32 secret values");return result;
  }
  private oauthProvider(c: Connector): OAuthClientProvider {
    c.oauthData ??= {};
    const data=c.oauthData; const save=()=>this.persist();
    return {
      redirectUrl: this.oauthRedirect,
      clientMetadata: {client_name:"PockoBots",redirect_uris:[this.oauthRedirect],grant_types:["authorization_code","refresh_token"],response_types:["code"],token_endpoint_auth_method:"none"},
      state:()=>{const state=randomBytes(32).toString("hex");this.pending.set(state,{id:c.id,expires:Date.now()+600000});return state;},
      clientInformation:()=>data.client, saveClientInformation:async value=>{data.client=value;await save();},
      tokens:()=>data.tokens, saveTokens:async value=>{data.tokens=value;await save();},
      saveCodeVerifier:async value=>{data.verifier=value;await save();},codeVerifier:()=>{if(!data.verifier)throw Error("OAuth login expired");return data.verifier;},
      redirectToAuthorization:async url=>{if(url.protocol!=="https:"&&!(url.protocol==="http:"&&["127.0.0.1","localhost","[::1]"].includes(url.hostname)))throw Error("OAuth requires HTTPS");const state=url.searchParams.get("state"),pending=state?this.pending.get(state):undefined;if(!pending||pending.id!==c.id)throw Error("OAuth state was not issued by this app");pending.url=url.href;},
      invalidateCredentials:async scope=>{if(scope==="all"||scope==="tokens")delete data.tokens;if(scope==="all"||scope==="client")delete data.client;if(scope==="all"||scope==="verifier")delete data.verifier;await save();}
    };
  }
  async startOAuth(id: string) {
    this.require([id]);const c=this.records.get(id)!;if(c.transport!=="http"||!c.oauth)throw Error("This connection does not use MCP OAuth");
    if(this.githubTarget(c)){await this.disconnect(id);return this.github.start(id);}
    for(const [state,p] of this.pending)if(p.id===id||p.expires<Date.now())this.pending.delete(state);
    await this.disconnect(id); const result=await auth(this.oauthProvider(c),{serverUrl:c.url,fetchFn:(url,options)=>fetch(url,{...options,signal:AbortSignal.timeout(20000)})});
    if(result==="AUTHORIZED")return {status:"authorized"};
    const pending=[...this.pending.values()].find(p=>p.id===id&&p.url);if(!pending)throw Error("OAuth server did not supply an authorization URL");return {status:"authorization_required",authorizationUrl:pending.url};
  }
  async finishOAuth(state: unknown, code: unknown) {
    if(typeof state!=="string"||typeof code!=="string"||!code||code.length>8000)throw Error("Invalid OAuth callback");const pending=this.pending.get(state);this.pending.delete(state);
    if(!pending||pending.expires<Date.now())throw Error("OAuth login expired or state does not match");
    const c=this.records.get(pending.id);if(!c?.oauth)throw Error("OAuth connection was removed");
    const result=await auth(this.oauthProvider(c),{serverUrl:c.url,authorizationCode:code,fetchFn:(url,options)=>fetch(url,{...options,signal:AbortSignal.timeout(20000)})});
    if(result!=="AUTHORIZED")throw Error("OAuth authorization did not finish");if(c.oauthData)delete c.oauthData.verifier;await this.persist();return {id:c.id,status:"authorized"};
  }
  private persist() { return this.store.write("connectors", [...this.records.values()]); }
  async remove(id: string) { this.github.cancel(id); await this.disconnect(id); this.records.delete(id); await this.persist(); }
  private async disconnect(id: string) { const client = this.clients.get(id); this.clients.delete(id); if (client) try { await (await client).close(); } catch {} }
  private client(id: string): Promise<Client> {
    this.require([id]); const existing = this.clients.get(id); if (existing) return existing;
    const c = this.records.get(id)!;
    const pending = (async () => {
      const client = new Client({ name: "pocket-agent", version: "0.6.0" }, { capabilities: {} });
      const transport = c.transport === "http"
        ? new StreamableHTTPClientTransport(new URL(c.url), { authProvider: c.oauth ? this.oauthProvider(c) : undefined, requestInit: { headers: { ...c.headers, ...(c.token ? { Authorization: "Bearer " + c.token } : {}) } } })
        : new StdioClientTransport({ command: c.command, args: c.args, env: {...process.env as Record<string,string>, ...c.env}, stderr: "pipe" });
      if (transport instanceof StdioClientTransport) transport.stderr?.on("data", () => {});
      try { await client.connect(transport, { timeout: 20000 }); return client; }
      catch (e) { await client.close().catch(() => {}); this.clients.delete(id); throw Error("MCP connection failed: " + this.redact(String(e))); }
    })(); this.clients.set(id, pending); return pending;
  }
  private builtinTools(c: Connector): Array<{ name: string; description: string; inputSchema: Record<string, unknown> }> | null {
    if (c.transport === "x-api") return X_API_TOOLS;
    if (c.transport === "rest") {
      return [{
        name: "api_request",
        description: `Send an authenticated HTTP request to ${c.name} (${c.url}). Authentication headers and tokens are injected privately by PockoBots.${c.notes ? " Notes: " + c.notes : ""}`,
        inputSchema: {
          type: "object",
          properties: {
            method: { type: "string", enum: ["GET", "POST", "PUT", "PATCH", "DELETE"], description: "HTTP method (default GET)." },
            path: { type: "string", description: "Relative endpoint path appended to the configured base URL (e.g. /v1/items)." },
            query: { type: "object", additionalProperties: { type: "string" }, description: "Optional query string parameters." },
            body: { description: "Optional JSON request body for POST/PUT/PATCH." },
          },
          required: ["path"],
        },
      }];
    }
    return null;
  }
  private async callBuiltin(c: Connector, name: string, args: Record<string, unknown>, signal?: AbortSignal) {
    if (c.transport === "x-api") {
      const bearer = c.env?.X_BEARER_TOKEN || c.token || "";
      const data = await callXApiTool(name, args, bearer, signal);
      return { content: [{ type: "text" as const, text: this.redact(JSON.stringify(data)) }] };
    }
    if (c.transport === "rest") {
      if (name !== "api_request") throw Error(`Unknown REST API tool: ${name}`);
      const method = String(args.method || "GET").toUpperCase();
      if (!["GET", "POST", "PUT", "PATCH", "DELETE"].includes(method)) throw Error("Unsupported HTTP method");
      const rawPath = String(args.path ?? "").trim();
      if (!rawPath || /^https?:\/\//i.test(rawPath) || rawPath.startsWith("//") || rawPath.includes("..")) {
        throw Error("Use a relative path under the configured API base URL (for example /v1/items)");
      }
      const base = new URL(c.url.endsWith("/") ? c.url : c.url + "/");
      const target = new URL(rawPath.replace(/^\/+/, ""), base);
      if (target.origin !== base.origin) throw Error("Request path must stay on the configured API host");
      if (args.query && typeof args.query === "object" && !Array.isArray(args.query)) {
        for (const [k, v] of Object.entries(args.query as Record<string, unknown>)) {
          if (v !== undefined && v !== null) target.searchParams.set(k, String(v));
        }
      }
      const headers: Record<string, string> = { Accept: "application/json", ...c.headers };
      if (c.token && !Object.keys(headers).some(k => k.toLowerCase() === "authorization")) {
        headers.Authorization = "Bearer " + c.token;
      }
      let body: string | undefined;
      if (args.body !== undefined && !["GET", "DELETE"].includes(method)) {
        body = typeof args.body === "string" ? args.body : JSON.stringify(args.body);
        if (!Object.keys(headers).some(k => k.toLowerCase() === "content-type")) headers["Content-Type"] = "application/json";
      }
      const response = await fetch(target.href, {
        method, headers, body,
        signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(25000)]) : AbortSignal.timeout(25000),
      });
      const text = await response.text();
      return {
        content: [{ type: "text" as const, text: this.redact(JSON.stringify({ status: response.status, ok: response.ok, url: target.href, body: text.slice(0, 25000) })) }],
        isError: !response.ok,
      };
    }
    throw Error("Not a built-in connector");
  }
  async inspect(id: string) {
    this.require([id]); const c = this.records.get(id)!;
    const builtin = this.builtinTools(c);
    if (builtin) {
      if (c.transport === "x-api" && !(c.env?.X_BEARER_TOKEN || c.token)) throw Error("Enter your X API v2 Bearer Token first");
      return { tools: builtin.map(t => ({ name: t.name, description: t.description })), connected: true };
    }
    const client = await this.client(id); const result = await client.listTools({}, { timeout: 20000 }); return { tools: result.tools.map(t => ({ name: t.name, description: t.description })), connected: true };
  }
  async discover(id:string,query=''){
    this.require([id]);const c=this.records.get(id)!;if(c.oauth&&!c.oauthData?.tokens)throw Error('Sign in to '+c.name+' in Marketplace first.');
    const builtin=this.builtinTools(c);
    const tools:any[]=builtin?[...builtin]:[];
    let cursor:string|undefined;
    if(!builtin){
      const client=await this.client(id);
      for(let page=0;page<10;page++){const result=await client.listTools({cursor},{timeout:20000});tools.push(...result.tools);cursor=result.nextCursor;if(!cursor)break;}
    }
    const terms=String(query).toLowerCase().split(/\s+/).filter(Boolean);const matches=tools.filter(t=>terms.every(term=>(t.name+' '+(t.description||'')).toLowerCase().includes(term)));
    return {connection:c.name,tools:matches.slice(0,20),more:matches.length>20||!!cursor,note:'Use call_integration_tool with the tool name and its inputSchema. Narrow the query if more is true.'};
  }
  async call(id:string,name:string,args:Record<string,unknown>,signal?:AbortSignal){
    this.require([id]);const c=this.records.get(id)!;if(c.oauth&&!c.oauthData?.tokens)throw Error('Sign in to '+c.name+' in Marketplace first.');
    if(typeof name!=='string'||!name||name.length>200||!args||typeof args!=='object'||Array.isArray(args))throw Error('Invalid integration tool call');
    if(this.builtinTools(c))return this.callBuiltin(c,name,args,signal);
    const client=await this.client(id);return client.callTool({name,arguments:args},undefined,{signal,timeout:30000});
  }
  async tools(ids: string[]): Promise<AgentTool<any>[]> {
    this.require(ids); const tools: AgentTool<any>[] = [];
    for (const id of ids) {
      const c = this.records.get(id)!;
      const builtin = this.builtinTools(c);
      if (builtin) {
        for (const t of builtin) {
          if (tools.length >= 64) throw Error("Selected connections expose too many tools (maximum 64)");
          const name = "mcp_" + id.replaceAll("-", "").slice(0, 8) + "_" + t.name.replace(/[^a-zA-Z0-9_]/g, "_").slice(0, 42);
          tools.push({ name, label: t.name, description: (c.name + ": " + t.description).slice(0, 3000), parameters: t.inputSchema as any,
            execute: async (_call, args, signal) => {
              const result = await this.callBuiltin(c, t.name, args as Record<string, unknown>, signal);
              return { content: result.content, details: {}, isError: !!result.isError };
            } });
        }
        continue;
      }
      const client = await this.client(id); let cursor: string | undefined;
      for (let page = 0; page < 5; page++) {
        const result = await client.listTools({ cursor }, { timeout: 20000 });
        for (const t of result.tools) {
          if (tools.length >= 64) throw Error("Selected connections expose too many tools (maximum 64)");
          const name = "mcp_" + id.replaceAll("-", "").slice(0, 8) + "_" + t.name.replace(/[^a-zA-Z0-9_]/g, "_").slice(0, 42);
          if (tools.some(other => other.name === name)) throw Error("MCP tool names conflict");
          tools.push({ name, label: t.name, description: (this.records.get(id)!.name + ": " + (t.description || t.name)).slice(0, 3000), parameters: t.inputSchema as any,
            execute: async (_call, args, signal) => {
              const result = await client.callTool({ name: t.name, arguments: args as Record<string, unknown> }, undefined, { signal, timeout: 30000 });
              return { content: [{ type: "text" as const, text: this.redact(JSON.stringify(result)).slice(0, 30000) }], details: {}, isError: !!result.isError };
            } });
        }
        cursor = result.nextCursor; if (!cursor) break;
      }
    }
    return tools;
  }
  async close() { this.github.close(); await Promise.all([...this.clients.keys()].map(id => this.disconnect(id))); }
}
